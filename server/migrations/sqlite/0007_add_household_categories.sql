-- Ported from Alembic revision 0007_add_household_categories (generated via `alembic upgrade --sql`)
-- NOTE: SQLite 전용으로 PK `id` 를 INTEGER(rowid 별칭)로 보정함 (Alembic 원본은 BIGINT 라 자동증가되지 않음)

CREATE TABLE household_categories (
    id INTEGER NOT NULL, 
    household_id BIGINT NOT NULL, 
    code VARCHAR(30) NOT NULL, 
    name VARCHAR(50) NOT NULL, 
    icon VARCHAR(50), 
    color_hex VARCHAR(16), 
    sort_order INTEGER DEFAULT '0' NOT NULL, 
    is_default BOOLEAN DEFAULT 0 NOT NULL, 
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    PRIMARY KEY (id), 
    FOREIGN KEY(household_id) REFERENCES households (id) ON DELETE CASCADE, 
    CONSTRAINT uq_household_categories_code UNIQUE (household_id, code)
);

CREATE INDEX ix_household_categories_sort ON household_categories (household_id, sort_order);
