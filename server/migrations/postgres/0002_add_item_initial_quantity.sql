-- Ported from Alembic revision 0002_add_item_initial_quantity (generated via `alembic upgrade --sql`)

ALTER TABLE items ADD COLUMN initial_quantity NUMERIC(10, 2) DEFAULT '1.00' NOT NULL;

UPDATE items SET initial_quantity = quantity;
