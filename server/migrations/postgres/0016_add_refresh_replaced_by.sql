-- Phase 76: 회전으로 폐기된 리프레시 토큰이 어떤 토큰으로 바뀌었는지 기록한다.
-- 앱이 회전 응답을 받지 못해 같은 토큰을 짧은 유예 시간 안에 다시 보내면, 후속 토큰이 아직 살아 있을 때만
-- 새 토큰을 다시 발급한다(로그아웃·전체 폐기로 폐기된 토큰은 이 값이 없어 재발급하지 않음).
ALTER TABLE refresh_tokens ADD COLUMN replaced_by_id BIGINT;
