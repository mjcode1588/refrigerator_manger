-- Phase 145: 가구 못 먹는 재료 설정과 `요리했어요` 기록.
-- household_menu_preferences: 가구당 한 행. avoid_ingredients 는 JSON 문자열 배열(최대 20개, 각 50자).
-- menu_cooked_events: 같은 가구·같은 메뉴(정규화 이름 title_key)는 KST 하루(cooked_date) 한 번.
-- 보존 기간(180일)이 지난 기록은 주기 정리 작업이 500행씩 지운다.

CREATE TABLE household_menu_preferences (
    household_id BIGINT NOT NULL, 
    avoid_ingredients TEXT NOT NULL, 
    updated_at DATETIME NOT NULL, 
    updated_by BIGINT, 
    PRIMARY KEY (household_id), 
    FOREIGN KEY(household_id) REFERENCES households (id) ON DELETE CASCADE, 
    FOREIGN KEY(updated_by) REFERENCES users (id) ON DELETE SET NULL
);

CREATE TABLE menu_cooked_events (
    id INTEGER NOT NULL, 
    household_id BIGINT NOT NULL, 
    recommendation_id BIGINT, 
    menu_index INTEGER NOT NULL, 
    menu_title VARCHAR(150) NOT NULL, 
    title_key VARCHAR(150) NOT NULL, 
    cooked_date DATE NOT NULL, 
    cooked_by BIGINT, 
    cooked_at DATETIME NOT NULL, 
    PRIMARY KEY (id), 
    FOREIGN KEY(household_id) REFERENCES households (id) ON DELETE CASCADE, 
    FOREIGN KEY(recommendation_id) REFERENCES menu_recommendations (id) ON DELETE SET NULL, 
    FOREIGN KEY(cooked_by) REFERENCES users (id) ON DELETE SET NULL
);

CREATE UNIQUE INDEX ux_menu_cooked_events_daily ON menu_cooked_events (household_id, title_key, cooked_date);

CREATE INDEX ix_menu_cooked_events_household_cooked ON menu_cooked_events (household_id, cooked_at);

CREATE INDEX ix_menu_cooked_events_cooked_at ON menu_cooked_events (cooked_at);
