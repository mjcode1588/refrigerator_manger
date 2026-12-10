-- Phase 36 품목 묶음(로트): 유통기한·개봉 상태별 수량 (docs/03-features/06-item-lots.md)
-- NOTE: SQLite 전용으로 PK `id` 를 INTEGER(rowid 별칭)로 선언함
-- items.quantity / items.expiry_date 는 ACTIVE 묶음의 합계 / 최솟값 캐시로 유지된다.

CREATE TABLE item_lots (
    id INTEGER NOT NULL, 
    item_id BIGINT NOT NULL, 
    household_id BIGINT NOT NULL, 
    quantity NUMERIC(10, 2) NOT NULL, 
    initial_quantity NUMERIC(10, 2) NOT NULL, 
    expiry_date DATE, 
    opened_at DATE, 
    memo VARCHAR(200), 
    status VARCHAR(20) DEFAULT 'ACTIVE' NOT NULL, 
    created_by BIGINT NOT NULL, 
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    PRIMARY KEY (id), 
    FOREIGN KEY(item_id) REFERENCES items (id) ON DELETE CASCADE, 
    FOREIGN KEY(household_id) REFERENCES households (id) ON DELETE CASCADE, 
    FOREIGN KEY(created_by) REFERENCES users (id)
);

CREATE INDEX ix_item_lots_item_status ON item_lots (item_id, status);

CREATE INDEX ix_item_lots_household_expiry ON item_lots (household_id, status, expiry_date);

-- 백필: 모든 기존 품목에 묶음 1개 (수량·초기 수량·기한·상태·등록자·시각 복사, 미개봉)
INSERT INTO item_lots (item_id, household_id, quantity, initial_quantity, expiry_date, opened_at, memo, status, created_by, created_at, updated_at) 
SELECT id, household_id, quantity, initial_quantity, expiry_date, NULL, NULL, status, created_by, created_at, updated_at 
FROM items ORDER BY id;
