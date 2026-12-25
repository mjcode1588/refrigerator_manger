-- Phase 242: 추천 한 번의 실행 요약(운영자 전용 — 경로·대체 사유 코드·단계별 시간·빠진 메뉴 수 등, 수치와 코드만).
-- NULL 허용 열 추가라 기존 행을 다시 쓰지 않는다(채워 넣기 없음). 앱 응답에는 싣지 않는다.
ALTER TABLE menu_recommendations ADD COLUMN trace_json TEXT NULL;
