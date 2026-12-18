-- Phase 164: 메뉴 평가(좋아요·별로예요).
-- menu_feedback: 같은 가구·같은 메뉴(정규화 이름 title_key, 요리했어요와 같은 정규화)는 마지막 평가 한 행.
-- rating 은 'LIKE' 또는 'DISLIKE'. 평가 취소(null)는 행을 지운다.
-- 보존 기간(365일, updated_at 기준)이 지난 평가는 주기 정리 작업이 500행씩 지운다.

CREATE TABLE menu_feedback (
    id INTEGER NOT NULL, 
    household_id BIGINT NOT NULL, 
    recommendation_id BIGINT, 
    menu_index INTEGER NOT NULL, 
    menu_title VARCHAR(150) NOT NULL, 
    title_key VARCHAR(150) NOT NULL, 
    dish_type VARCHAR(20), 
    rating VARCHAR(10) NOT NULL, 
    rated_by BIGINT, 
    created_at DATETIME NOT NULL, 
    updated_at DATETIME NOT NULL, 
    PRIMARY KEY (id), 
    FOREIGN KEY(household_id) REFERENCES households (id) ON DELETE CASCADE, 
    FOREIGN KEY(recommendation_id) REFERENCES menu_recommendations (id) ON DELETE SET NULL, 
    FOREIGN KEY(rated_by) REFERENCES users (id) ON DELETE SET NULL
);

CREATE UNIQUE INDEX ux_menu_feedback_title ON menu_feedback (household_id, title_key);

CREATE INDEX ix_menu_feedback_household_updated ON menu_feedback (household_id, updated_at);

CREATE INDEX ix_menu_feedback_updated_at ON menu_feedback (updated_at);
