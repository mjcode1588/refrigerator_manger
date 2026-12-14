-- Phase 54: 소비·폐기된 시각. 월별 통계(GET /items/stats)는 updated_at 대신 이 값을 기준으로 한다.
-- updated_at 은 사진 정리·카테고리 삭제·보관 장소 이동 등으로도 바뀌므로 통계 기준으로 쓸 수 없다.

ALTER TABLE items ADD COLUMN finished_at DATETIME;

-- 기존 완료 품목: 우선 updated_at 으로 채운다.
UPDATE items SET finished_at = updated_at WHERE status IN ('CONSUMED', 'DISCARDED');

-- 활동 기록이 남아 있으면 마지막 소비·폐기 기록 시각으로 보정한다 (updated_at 이 이미 밀린 행 복구).
UPDATE items SET finished_at = (
    SELECT MAX(a.created_at) FROM activity_logs a
    WHERE a.entity_type = 'ITEM' AND a.entity_id = items.id
      AND a.action_type IN ('CONSUMED', 'DISCARDED', 'LOT_DISCARDED')
)
WHERE status IN ('CONSUMED', 'DISCARDED') AND EXISTS (
    SELECT 1 FROM activity_logs a
    WHERE a.entity_type = 'ITEM' AND a.entity_id = items.id
      AND a.action_type IN ('CONSUMED', 'DISCARDED', 'LOT_DISCARDED')
);
