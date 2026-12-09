-- Ported from Alembic revision 0004_add_user_credentials (generated via `alembic upgrade --sql`)

ALTER TABLE users ADD COLUMN username VARCHAR(64);

ALTER TABLE users ADD COLUMN password_hash VARCHAR(255);

ALTER TABLE users ADD COLUMN failed_login_attempts INTEGER DEFAULT '0' NOT NULL;

ALTER TABLE users ADD COLUMN locked_until TIMESTAMP WITH TIME ZONE;

CREATE UNIQUE INDEX ix_users_username ON users (username);
