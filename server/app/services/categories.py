import uuid

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.core.errors import AppError
from app.db.models.category import HouseholdCategory

DEFAULT_CATEGORIES: tuple[tuple[str, str, str, str, int], ...] = (
    ("FRESH", "신선식품", "eco", "#00685F", 0),
    ("MEAT_FISH", "육류/수산", "set_meal", "#DC2626", 1),
    ("DAIRY", "유제품", "egg", "#2563EB", 2),
    ("PROCESSED", "가공/완제품", "inventory_2", "#D97706", 3),
    ("BEVERAGE", "음료", "local_cafe", "#0891B2", 4),
    ("SAUCE", "양념/소스", "soup_kitchen", "#7C3AED", 5),
    ("ETC", "기타", "category", "#64748B", 6),
)


def list_household_categories(db: Session, household_id: int) -> list[HouseholdCategory]:
    stmt = (
        select(HouseholdCategory)
        .where(HouseholdCategory.household_id == household_id)
        .order_by(HouseholdCategory.sort_order, HouseholdCategory.id)
    )
    return list(db.execute(stmt).scalars().all())


def ensure_default_categories(
    db: Session, household_id: int
) -> tuple[list[HouseholdCategory], bool]:
    existing = list_household_categories(db, household_id)
    if existing:
        return existing, False

    seeded = [
        HouseholdCategory(
            household_id=household_id,
            code=code,
            name=name,
            icon=icon,
            color_hex=color_hex,
            sort_order=sort_order,
            is_default=True,
        )
        for code, name, icon, color_hex, sort_order in DEFAULT_CATEGORIES
    ]
    db.add_all(seeded)
    db.flush()
    return seeded, True


def generate_custom_category_code(existing_codes: set[str]) -> str:
    for _ in range(20):
        candidate = f"CUSTOM_{uuid.uuid4().hex[:8].upper()}"
        if candidate not in existing_codes:
            return candidate
    raise AppError("CATEGORY_CODE_GENERATION_FAILED", "카테고리 코드 생성에 실패했습니다.", 500)


def validate_category_code(db: Session, household_id: int, code: str) -> str:
    normalized = code.strip().upper()
    categories, _ = ensure_default_categories(db, household_id)
    valid_codes = {cat.code for cat in categories}
    if normalized not in valid_codes:
        raise AppError(
            "INVALID_CATEGORY",
            f"존재하지 않는 카테고리 코드입니다: {normalized}",
            400,
        )
    return normalized
