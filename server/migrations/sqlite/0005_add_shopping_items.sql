-- Ported from Alembic revision 0005_add_shopping_items (generated via `alembic upgrade --sql`)
-- NOTE: SQLite 전용으로 PK `id` 를 INTEGER(rowid 별칭)로 보정함 (Alembic 원본은 BIGINT 라 자동증가되지 않음)

CREATE TABLE shopping_items (
    id INTEGER NOT NULL, 
    household_id BIGINT NOT NULL, 
    name VARCHAR(150) NOT NULL, 
    category VARCHAR(30) DEFAULT 'ETC' NOT NULL, 
    quantity NUMERIC(10, 2) DEFAULT '1.00' NOT NULL, 
    unit VARCHAR(30) DEFAULT '개' NOT NULL, 
    memo VARCHAR(500), 
    is_purchased BOOLEAN DEFAULT false NOT NULL, 
    purchased_by BIGINT, 
    purchased_at DATETIME, 
    created_by BIGINT NOT NULL, 
    updated_by BIGINT NOT NULL, 
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    PRIMARY KEY (id), 
    FOREIGN KEY(household_id) REFERENCES households (id) ON DELETE CASCADE, 
    FOREIGN KEY(purchased_by) REFERENCES users (id) ON DELETE SET NULL, 
    FOREIGN KEY(created_by) REFERENCES users (id), 
    FOREIGN KEY(updated_by) REFERENCES users (id)
);

CREATE INDEX ix_shopping_items_household_purchased ON shopping_items (household_id, is_purchased, created_at);
