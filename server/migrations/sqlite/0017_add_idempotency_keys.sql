-- Phase 137: 생성 요청 중복 방지 키(`Idempotency-Key` 머리글).
-- 같은 사용자·같은 경로(scope = "POST /households/{household_id}/items" 처럼 메서드 + 경로 틀)·같은 키로
-- 다시 온 요청은 처음 성공 응답(status_code·content_type·response_body)을 그대로 돌려준다.
-- completed_at 이 NULL 이면 처음 요청이 아직 처리 중이다. 보존 기간(IDEMPOTENCY_KEY_RETENTION_HOURS, 기본 24시간)이
-- 지난 행은 주기 정리 작업이 지운다.

CREATE TABLE idempotency_keys (
    id INTEGER NOT NULL, 
    user_id INTEGER NOT NULL, 
    scope VARCHAR(160) NOT NULL, 
    idempotency_key VARCHAR(128) NOT NULL, 
    request_hash VARCHAR(64) NOT NULL, 
    status_code INTEGER, 
    content_type VARCHAR(255), 
    response_body TEXT, 
    created_at DATETIME NOT NULL, 
    completed_at DATETIME, 
    PRIMARY KEY (id), 
    FOREIGN KEY(user_id) REFERENCES users (id) ON DELETE CASCADE
);

CREATE UNIQUE INDEX ux_idempotency_keys_user_scope_key ON idempotency_keys (user_id, scope, idempotency_key);

CREATE INDEX ix_idempotency_keys_created_at ON idempotency_keys (created_at);
