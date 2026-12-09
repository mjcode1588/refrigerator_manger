from datetime import UTC, datetime

from fastapi import APIRouter, Depends, Response, status
from sqlalchemy import delete, select
from sqlalchemy.orm import Session

from app.api.deps import get_household_membership
from app.core.errors import AppError
from app.db.models import HouseholdMember, Item, ShoppingItem, StorageLocation, User
from app.db.session import get_db
from app.schemas.item import ItemStatus
from app.schemas.shopping_item import (
    ClearPurchasedResponse,
    CreateShoppingItemRequest,
    MoveToInventoryRequest,
    MoveToInventoryResponse,
    ShoppingItemResponse,
    UpdateShoppingItemRequest,
)
from app.services.activity import record_activity
from app.services.categories import ensure_default_categories, validate_category_code

router = APIRouter(
    prefix="/households/{household_id}/shopping-items",
    tags=["shopping-items"],
)


def _get_shopping_item_or_404(
    db: Session, household_id: int, shopping_item_id: int
) -> ShoppingItem:
    item = db.get(ShoppingItem, shopping_item_id)
    if not item or item.household_id != household_id:
        raise AppError(
            "SHOPPING_ITEM_NOT_FOUND",
            "장보기 품목을 찾을 수 없습니다.",
            status.HTTP_404_NOT_FOUND,
        )
    return item


def _to_shopping_item_response(
    item: ShoppingItem, nickname_map: dict[int, str]
) -> ShoppingItemResponse:
    return ShoppingItemResponse(
        id=item.id,
        household_id=item.household_id,
        name=item.name,
        category=item.category,
        quantity=float(item.quantity),
        unit=item.unit,
        memo=item.memo,
        is_purchased=item.is_purchased,
        purchased_by=item.purchased_by,
        purchased_by_nickname=(
            nickname_map.get(item.purchased_by) if item.purchased_by is not None else None
        ),
        purchased_at=item.purchased_at,
        created_by=item.created_by,
        created_at=item.created_at,
        updated_at=item.updated_at,
    )


def _load_purchaser_nicknames(
    db: Session, items: list[ShoppingItem]
) -> dict[int, str]:
    purchaser_ids = {item.purchased_by for item in items if item.purchased_by is not None}
    if not purchaser_ids:
        return {}
    rows = db.execute(
        select(User.id, User.nickname).where(User.id.in_(purchaser_ids))
    ).all()
    return {row[0]: row[1] for row in rows}


@router.get("", response_model=list[ShoppingItemResponse])
def list_shopping_items(
    household_id: int,
    membership: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> list[ShoppingItemResponse]:
    items = list(
        db.execute(
            select(ShoppingItem).where(
                ShoppingItem.household_id == membership.household_id
            )
        )
        .scalars()
        .all()
    )
    items.sort(
        key=lambda item: (
            1 if item.is_purchased else 0,
            -(
                item.purchased_at.timestamp()
                if item.is_purchased and item.purchased_at is not None
                else item.created_at.timestamp()
            ),
            -item.id,
        )
    )
    nickname_map = _load_purchaser_nicknames(db, items)
    return [_to_shopping_item_response(item, nickname_map) for item in items]


@router.post(
    "", response_model=ShoppingItemResponse, status_code=status.HTTP_201_CREATED
)
def create_shopping_item(
    household_id: int,
    payload: CreateShoppingItemRequest,
    membership: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> ShoppingItemResponse:
    category_code = validate_category_code(db, membership.household_id, payload.category)
    item = ShoppingItem(
        household_id=membership.household_id,
        name=payload.name,
        category=category_code,
        quantity=payload.quantity,
        unit=payload.unit,
        memo=payload.memo,
        is_purchased=False,
        purchased_by=None,
        purchased_at=None,
        created_by=membership.user_id,
        updated_by=membership.user_id,
    )
    db.add(item)
    db.flush()

    record_activity(
        db,
        household_id=membership.household_id,
        actor_user_id=membership.user_id,
        entity_type="SHOPPING_ITEM",
        entity_id=item.id,
        action_type="CREATED",
        detail={"name": item.name, "quantity": float(item.quantity), "unit": item.unit},
    )
    db.commit()
    db.refresh(item)
    return _to_shopping_item_response(item, {})


@router.patch("/{shopping_item_id}", response_model=ShoppingItemResponse)
def update_shopping_item(
    household_id: int,
    shopping_item_id: int,
    payload: UpdateShoppingItemRequest,
    membership: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> ShoppingItemResponse:
    item = _get_shopping_item_or_404(db, membership.household_id, shopping_item_id)
    was_purchased = item.is_purchased

    if payload.name is not None:
        item.name = payload.name
    if payload.category is not None:
        item.category = validate_category_code(
            db, membership.household_id, payload.category
        )
    if payload.quantity is not None:
        item.quantity = payload.quantity
    if payload.unit is not None:
        item.unit = payload.unit
    if payload.clear_memo:
        item.memo = None
    elif payload.memo is not None:
        item.memo = payload.memo

    action_type = "UPDATED"
    if payload.is_purchased is not None:
        if payload.is_purchased and not was_purchased:
            item.is_purchased = True
            item.purchased_by = membership.user_id
            item.purchased_at = datetime.now(UTC)
            action_type = "PURCHASED"
        elif not payload.is_purchased and was_purchased:
            item.is_purchased = False
            item.purchased_by = None
            item.purchased_at = None
            action_type = "UNPURCHASED"

    item.updated_by = membership.user_id
    record_activity(
        db,
        household_id=membership.household_id,
        actor_user_id=membership.user_id,
        entity_type="SHOPPING_ITEM",
        entity_id=item.id,
        action_type=action_type,
        detail={"name": item.name, "is_purchased": item.is_purchased},
    )
    db.commit()
    db.refresh(item)
    nickname_map = _load_purchaser_nicknames(db, [item])
    return _to_shopping_item_response(item, nickname_map)


@router.delete("/{shopping_item_id}", status_code=status.HTTP_204_NO_CONTENT)
def delete_shopping_item(
    household_id: int,
    shopping_item_id: int,
    membership: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> Response:
    item = _get_shopping_item_or_404(db, membership.household_id, shopping_item_id)
    record_activity(
        db,
        household_id=membership.household_id,
        actor_user_id=membership.user_id,
        entity_type="SHOPPING_ITEM",
        entity_id=item.id,
        action_type="DELETED",
        detail={"name": item.name},
    )
    db.delete(item)
    db.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.post("/clear-purchased", response_model=ClearPurchasedResponse)
def clear_purchased_shopping_items(
    household_id: int,
    membership: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> ClearPurchasedResponse:
    result = db.execute(
        delete(ShoppingItem).where(
            ShoppingItem.household_id == membership.household_id,
            ShoppingItem.is_purchased.is_(True),
        )
    )
    deleted_count = int(result.rowcount or 0)
    if deleted_count > 0:
        record_activity(
            db,
            household_id=membership.household_id,
            actor_user_id=membership.user_id,
            entity_type="SHOPPING_ITEM",
            entity_id=membership.household_id,
            action_type="CLEARED",
            detail={"deleted_count": deleted_count},
        )
    db.commit()
    return ClearPurchasedResponse(deleted_count=deleted_count)


@router.post(
    "/move-to-inventory",
    response_model=MoveToInventoryResponse,
    status_code=status.HTTP_201_CREATED,
)
def move_shopping_items_to_inventory(
    household_id: int,
    payload: MoveToInventoryRequest,
    membership: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> MoveToInventoryResponse:
    hh_id = membership.household_id
    fallback_categories, _ = ensure_default_categories(db, hh_id)
    fallback_code = fallback_categories[0].code if fallback_categories else "ETC"

    # 모든 대상 위치와 장보기 품목 소속 선검증
    requested_loc_ids = {e.location_id for e in payload.items}
    valid_locs = {
        loc.id
        for loc in db.execute(
            select(StorageLocation).where(
                StorageLocation.household_id == hh_id,
                StorageLocation.id.in_(requested_loc_ids),
            )
        )
        .scalars()
        .all()
    }
    if len(valid_locs) != len(requested_loc_ids):
        raise AppError("LOCATION_NOT_FOUND", "입고할 보관 장소를 찾을 수 없습니다.", 404)

    created_item_ids: list[int] = []
    moved_names: list[str] = []
    seen_shopping_ids: set[int] = set()

    for entry in payload.items:
        if entry.shopping_item_id in seen_shopping_ids:
            continue
        seen_shopping_ids.add(entry.shopping_item_id)
        shopping = _get_shopping_item_or_404(db, hh_id, entry.shopping_item_id)
        try:
            category_code = validate_category_code(db, hh_id, shopping.category)
        except AppError:
            category_code = fallback_code

        inv_item = Item(
            household_id=hh_id,
            location_id=entry.location_id,
            name=shopping.name,
            category=category_code,
            quantity=shopping.quantity,
            initial_quantity=shopping.quantity,
            unit=shopping.unit,
            expiry_date=entry.expiry_date,
            expiry_type=(
                entry.expiry_type.value if entry.expiry_date is not None else "NONE"
            ),
            status=ItemStatus.ACTIVE.value,
            memo=shopping.memo,
            created_by=membership.user_id,
            updated_by=membership.user_id,
        )
        db.add(inv_item)
        db.flush()
        created_item_ids.append(inv_item.id)
        moved_names.append(inv_item.name)
        db.delete(shopping)

    if created_item_ids:
        record_activity(
            db,
            household_id=hh_id,
            actor_user_id=membership.user_id,
            entity_type="ITEM",
            entity_id=created_item_ids[0],
            action_type="CREATED",
            detail={
                "source": "shopping_list",
                "moved_count": len(created_item_ids),
                "name": moved_names[0]
                if len(moved_names) == 1
                else f"{moved_names[0]} 외 {len(moved_names) - 1}건",
            },
        )
    db.commit()
    return MoveToInventoryResponse(
        moved_count=len(created_item_ids),
        created_item_ids=created_item_ids,
    )
