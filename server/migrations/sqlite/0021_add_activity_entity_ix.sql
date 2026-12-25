-- Phase 226: 한 품목의 활동 기록(GET /households/{id}/activities?item_id=, 되돌리기의 마지막 종료 기록 조회)은
-- `household_id = ? AND entity_type = 'ITEM' AND entity_id = ? ORDER BY id DESC` 로 읽는다. 기존
-- (household_id, created_at)·(household_id, id) 인덱스로는 가구의 기록 전체를 거꾸로 훑으며 걸러야 했다.
CREATE INDEX IF NOT EXISTS ix_activity_logs_entity ON activity_logs (household_id, entity_type, entity_id, id);
