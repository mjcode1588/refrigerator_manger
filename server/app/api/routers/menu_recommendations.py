import json

from fastapi import APIRouter, Depends, Query, status
from sqlalchemy import desc, select
from sqlalchemy.orm import Session

from app.api.deps import get_household_membership
from app.core.errors import AppError
from app.core.rate_limit import limit_ai_menu
from app.db.models import Household, HouseholdMember, Item, MenuRecommendation, ShoppingItem
from app.db.session import get_db
from app.schemas.menu_recommendation import (
    AddMissingToShoppingRequest,
    AddMissingToShoppingResponse,
    MenuRecommendationAgentOutput,
    MenuRecommendationRequest,
    MenuRecommendationResponse,
)
from app.services.activity import record_activity
from app.services.menu_agent import generate_menu_recommendation

router = APIRouter(
    prefix="/households/{household_id}/menu-recommendations",
    tags=["menu-recommendations"],
)


def _to_response(row: MenuRecommendation) -> MenuRecommendationResponse:
    parsed = MenuRecommendationAgentOutput.model_validate_json(row.result_json)
    return MenuRecommendationResponse(
        id=row.id,
        household_id=row.household_id,
        model_name=row.model_name,
        resolved_region=parsed.resolved_region,
        menus=parsed.menus,
        created_at=row.created_at,
    )


def _get_recommendation_or_404(
    db: Session,
    household_id: int,
    recommendation_id: int,
) -> MenuRecommendation:
    rec = db.get(MenuRecommendation, recommendation_id)
    if rec is None or rec.household_id != household_id:
        raise AppError(
            "MENU_RECOMMENDATION_NOT_FOUND",
            "메뉴 추천 기록을 찾을 수 없습니다.",
            status.HTTP_404_NOT_FOUND,
        )
    return rec


@router.post(
    "",
    response_model=MenuRecommendationResponse,
    status_code=status.HTTP_201_CREATED,
    dependencies=[Depends(limit_ai_menu)],
)
def create_menu_recommendation(
    household_id: int,
    payload: MenuRecommendationRequest,
    membership: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> MenuRecommendationResponse:
    household = db.get(Household, membership.household_id)
    if household is None:
        raise AppError("NOT_FOUND", "가구를 찾을 수 없습니다.", status.HTTP_404_NOT_FOUND)

    active_items = list(
        db.execute(
            select(Item).where(
                Item.household_id == membership.household_id,
                Item.status == "ACTIVE",
            )
        )
        .scalars()
        .all()
    )

    output, model_name = generate_menu_recommendation(
        household=household,
        active_items=active_items,
        request=payload,
    )

    record = MenuRecommendation(
        household_id=membership.household_id,
        requested_by=membership.user_id,
        request_context_json=json.dumps(payload.model_dump(mode="json"), ensure_ascii=False),
        result_json=output.model_dump_json(),
        model_name=model_name,
    )
    db.add(record)
    db.flush()

    record_activity(
        db,
        household_id=membership.household_id,
        actor_user_id=membership.user_id,
        entity_type="MENU_RECOMMENDATION",
        entity_id=record.id,
        action_type="CREATED",
        detail={
            "model_name": model_name,
            "menu_titles": [m.title for m in output.menus],
            "resolved_region": output.resolved_region,
        },
    )
    db.commit()
    db.refresh(record)
    return _to_response(record)


@router.get("", response_model=list[MenuRecommendationResponse])
def list_menu_recommendations(
    household_id: int,
    limit: int = Query(default=20, ge=1, le=50),
    membership: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> list[MenuRecommendationResponse]:
    rows = list(
        db.execute(
            select(MenuRecommendation)
            .where(MenuRecommendation.household_id == membership.household_id)
            .order_by(desc(MenuRecommendation.created_at), desc(MenuRecommendation.id))
            .limit(limit)
        )
        .scalars()
        .all()
    )
    return [_to_response(row) for row in rows]


@router.get("/{recommendation_id}", response_model=MenuRecommendationResponse)
def get_menu_recommendation(
    household_id: int,
    recommendation_id: int,
    membership: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> MenuRecommendationResponse:
    row = _get_recommendation_or_404(db, membership.household_id, recommendation_id)
    return _to_response(row)


@router.post(
    "/{recommendation_id}/add-to-shopping",
    response_model=AddMissingToShoppingResponse,
    status_code=status.HTTP_201_CREATED,
)
def add_missing_ingredients_to_shopping(
    household_id: int,
    recommendation_id: int,
    payload: AddMissingToShoppingRequest,
    membership: HouseholdMember = Depends(get_household_membership),
    db: Session = Depends(get_db),
) -> AddMissingToShoppingResponse:
    rec = _get_recommendation_or_404(db, membership.household_id, recommendation_id)

    created_ids: list[int] = []
    for entry in payload.items:
        shopping_item = ShoppingItem(
            household_id=membership.household_id,
            name=entry.name,
            category=entry.category.value,
            quantity=entry.quantity,
            unit=entry.unit,
            memo=entry.memo,
            is_purchased=False,
            purchased_by=None,
            purchased_at=None,
            created_by=membership.user_id,
            updated_by=membership.user_id,
        )
        db.add(shopping_item)
        db.flush()
        created_ids.append(shopping_item.id)

    record_activity(
        db,
        household_id=membership.household_id,
        actor_user_id=membership.user_id,
        entity_type="SHOPPING_ITEM",
        entity_id=rec.id,
        action_type="CREATED",
        detail={
            "source": "menu_recommendation",
            "recommendation_id": rec.id,
            "added_count": len(created_ids),
            "names": [e.name for e in payload.items],
        },
    )
    db.commit()
    return AddMissingToShoppingResponse(
        added_count=len(created_ids),
        shopping_item_ids=created_ids,
    )
