-- Ported from Alembic revision 0010_add_feature_requests (generated via `alembic upgrade --sql`)

CREATE TABLE feature_requests (
    id INTEGER NOT NULL, 
    user_id INTEGER NOT NULL, 
    category VARCHAR(20) DEFAULT 'FEATURE' NOT NULL, 
    title VARCHAR(120) NOT NULL, 
    content TEXT NOT NULL, 
    status VARCHAR(20) DEFAULT 'OPEN' NOT NULL, 
    app_version VARCHAR(64), 
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    PRIMARY KEY (id), 
    FOREIGN KEY(user_id) REFERENCES users (id) ON DELETE CASCADE
);

CREATE INDEX ix_feature_requests_status_created_at ON feature_requests (status, created_at);
