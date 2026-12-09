-- Ported from Alembic revision 0003_add_item_image_keys (generated via `alembic upgrade --sql`)

ALTER TABLE items ADD COLUMN detail_image_key VARCHAR(255);

ALTER TABLE items ADD COLUMN thumb_image_key VARCHAR(255);
