-- Ported from Alembic revision 0008_add_menu_job_status (generated via `alembic upgrade --sql`)

ALTER TABLE menu_recommendations ADD COLUMN status VARCHAR(20) DEFAULT 'SUCCEEDED' NOT NULL;

ALTER TABLE menu_recommendations ADD COLUMN progress_stage VARCHAR(100);

ALTER TABLE menu_recommendations ADD COLUMN error_code VARCHAR(64);

ALTER TABLE menu_recommendations ADD COLUMN error_message VARCHAR(500);
