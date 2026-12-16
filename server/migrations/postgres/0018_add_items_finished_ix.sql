-- Phase 141: 끝난 품목 목록(GET /households/{id}/items?status=CONSUMED|DISCARDED)은
-- `ORDER BY COALESCE(finished_at, updated_at) DESC, id DESC LIMIT 500`, 월별 통계는 같은 식의 범위로 읽는다.
-- 기존 (household_id, status, expiry_date) 인덱스로는 가구의 끝난 품목 전체를 읽고 정렬해야 했다.
-- 쿼리의 식과 글자 그대로 같아야 SQLite 도 이 식 인덱스를 쓴다.
CREATE INDEX ix_items_household_status_finished ON items (household_id, status, (COALESCE(finished_at, updated_at)), id);
-- Phase 141: AI 진행 중 작업 정리·재사용 조회(`status = 'RUNNING'`)가 가구 추천 기록 전체를 훑지 않게 하는 부분 인덱스.
CREATE INDEX ix_menu_recommendations_running ON menu_recommendations (household_id, created_at) WHERE status = 'RUNNING';
