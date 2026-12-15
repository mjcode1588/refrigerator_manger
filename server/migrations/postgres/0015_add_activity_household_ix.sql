-- Phase 70: 활동 기록 목록(GET /households/{id}/activities)은 household_id 로 거르고 id 역순 키셋
-- (`id < cursor ORDER BY id DESC LIMIT n`)으로 읽는다. 기존 (household_id, created_at) 인덱스로는 이 정렬을
-- 쓸 수 없어, 다른 가구 기록이 쌓이면 기본 키를 거꾸로 훑으며 거를 수 있다.
CREATE INDEX ix_activity_logs_household_id ON activity_logs (household_id, id);
