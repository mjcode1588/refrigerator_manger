from fastapi import APIRouter, Depends, Query, status
from sqlalchemy import update
from sqlalchemy.orm import Session

from app.api.deps import get_household_membership
from app.core.errors import AppError
from app.db.models import HouseholdCategory, HouseholdMember, Item, ShoppingItem
from app.db.session import get_db
from app.schemas.category import (
    CategoryResponse,
    CreateCategoryRequest,
    UpdateCategoryRequest,
)
from app.services.activity import record_activity
from app.services.categories import (
    ensure_default_categories,
    generate_custom_category_code,
)

router = APIRouter(
    prefix="/households/{household_id}/categories",
    tags=["categories"],
)


def _to_category_response(cat: HouseholdCategory) -> CategoryResponse:
    return CategoryResponse(
        id=cat.id,
        household_id=cat.household_id,
        code=cat.code,
        name=cat.name,
        icon=cat.icon,
        color_hex=cat.color_hex,
        sort_order=cat.sort_order,
        is_default=cat.is_default,
    )


@router.get("", response_model=list[CategoryResponse])
def list_categories(
    household_id: int,
    _member: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> list[CategoryResponse]:
    categories, seeded = ensure_default_categories(db, household_id)
    if seeded:
        db.commit()
    return [_to_category_response(cat) for cat in categories]


@router.post("", response_model=CategoryResponse, status_code=status.HTTP_201_CREATED)
def create_category(
    household_id: int,
    body: CreateCategoryRequest,
    member: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> CategoryResponse:
    categories, _ = ensure_default_categories(db, household_id)
    existing_codes = {c.code for c in categories}
    if any(c.name == body.name for c in categories):
        raise AppError(
            "CATEGORY_NAME_DUPLICATE",
            "이미 같은 이름의 카테고리가 존재합니다.",
            409,
        )

    next_order = (
        body.sort_order
        if body.sort_order is not None
        else max((c.sort_order for c in categories), default=-1) + 1
    )
    code = generate_custom_category_code(existing_codes)

    cat = HouseholdCategory(
        household_id=household_id,
        code=code,
        name=body.name,
        icon=body.icon or "label",
        color_hex=body.color_hex or "#00685F",
        sort_order=next_order,
        is_default=False,
    )
    db.add(cat)
    db.flush()

    record_activity(
        db,
        household_id=household_id,
        actor_user_id=member.user_id,
        entity_type="CATEGORY",
        entity_id=cat.id,
        action_type="CREATED",
        detail={"code": cat.code, "name": cat.name},
    )
    db.commit()
    db.refresh(cat)
    return _to_category_response(cat)


@router.patch("/{category_id}", response_model=CategoryResponse)
def update_category(
    household_id: int,
    category_id: int,
    body: UpdateCategoryRequest,
    member: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> CategoryResponse:
    categories, _ = ensure_default_categories(db, household_id)
    target = next((c for c in categories if c.id == category_id), None)
    if target is None:
        raise AppError("CATEGORY_NOT_FOUND", "카테고리를 찾을 수 없습니다.", 404)

    if body.name is not None and body.name != target.name:
        if any(c.id != category_id and c.name == body.name for c in categories):
            raise AppError(
                "CATEGORY_NAME_DUPLICATE",
                "이미 같은 이름의 카테고리가 존재합니다.",
                409,
            )
        target.name = body.name

    if "icon" in body.model_fields_set:
        target.icon = body.icon
    if "color_hex" in body.model_fields_set:
        target.color_hex = body.color_hex
    if body.sort_order is not None:
        target.sort_order = body.sort_order

    record_activity(
        db,
        household_id=household_id,
        actor_user_id=member.user_id,
        entity_type="CATEGORY",
        entity_id=target.id,
        action_type="UPDATED",
        detail={"code": target.code, "name": target.name},
    )
    db.commit()
    db.refresh(target)
    return _to_category_response(target)


@router.delete("/{category_id}")
def delete_category(
    household_id: int,
    category_id: int,
    move_to_code: str | None = Query(default=None, max_length=30),
    member: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> dict[str, str]:
    categories, _ = ensure_default_categories(db, household_id)
    target = next((c for c in categories if c.id == category_id), None)
    if target is None:
        raise AppError("CATEGORY_NOT_FOUND", "카테고리를 찾을 수 없습니다.", 404)

    if len(categories) <= 1:
        raise AppError(
            "LAST_CATEGORY_CANNOT_DELETE",
            "최소 1개 이상의 카테고리는 유지해야 합니다.",
            400,
        )

    remaining = [c for c in categories if c.id != category_id]
    remaining_codes = {c.code for c in remaining}

    if move_to_code is not None and move_to_code.strip():
        resolved_move_to = move_to_code.strip().upper()
        if resolved_move_to not in remaining_codes:
            raise AppError(
                "INVALID_MOVE_TARGET",
                "이관할 대상 카테고리를 찾을 수 없습니다.",
                400,
            )
    else:
        resolved_move_to = "ETC" if "ETC" in remaining_codes else remaining[0].code

    db.execute(
        update(Item)
        .where(Item.household_id == household_id, Item.category == target.code)
        .values(category=resolved_move_to)
    )
    db.execute(
        update(ShoppingItem)
        .where(
            ShoppingItem.household_id == household_id,
            ShoppingItem.category == target.code,
        )
        .values(category=resolved_move_to)
    )

    deleted_name = target.name
    deleted_code = target.code
    db.delete(target)

    record_activity(
        db,
        household_id=household_id,
        actor_user_id=member.user_id,
        entity_type="CATEGORY",
        entity_id=category_id,
        action_type="DELETED",
        detail={
            "code": deleted_code,
            "name": deleted_name,
            "move_to_code": resolved_move_to,
        },
    )
    db.commit()
    return {"status": "ok", "moved_to_code": resolved_move_to}
