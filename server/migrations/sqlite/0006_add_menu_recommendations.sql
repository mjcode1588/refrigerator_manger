-- Ported from Alembic revision 0006_add_menu_recommendations (generated via `alembic upgrade --sql`)
-- NOTE: SQLite 전용으로 PK `id` 를 INTEGER(rowid 별칭)로 보정함 (Alembic 원본은 BIGINT 라 자동증가되지 않음)

ALTER TABLE households ADD COLUMN region_name VARCHAR(100);

ALTER TABLE households ADD COLUMN preferred_marts VARCHAR(255);

CREATE TABLE menu_recommendations (
    id INTEGER NOT NULL, 
    household_id BIGINT NOT NULL, 
    requested_by BIGINT NOT NULL, 
    request_context_json TEXT NOT NULL, 
    result_json TEXT NOT NULL, 
    model_name VARCHAR(64) NOT NULL, 
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    PRIMARY KEY (id), 
    FOREIGN KEY(household_id) REFERENCES households (id) ON DELETE CASCADE, 
    FOREIGN KEY(requested_by) REFERENCES users (id)
);

CREATE INDEX ix_menu_recommendations_household_created ON menu_recommendations (household_id, created_at);
