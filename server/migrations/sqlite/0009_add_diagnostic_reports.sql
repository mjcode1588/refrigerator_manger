-- Ported from Alembic revision 0009_add_diagnostic_reports (generated via `alembic upgrade --sql`)

CREATE TABLE diagnostic_reports (
    id INTEGER NOT NULL, 
    user_id INTEGER NOT NULL, 
    app_version VARCHAR(64) NOT NULL, 
    device_model VARCHAR(100), 
    android_version VARCHAR(32), 
    event_count INTEGER DEFAULT '0' NOT NULL, 
    summary VARCHAR(300), 
    payload_text TEXT NOT NULL, 
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    expires_at DATETIME NOT NULL, 
    PRIMARY KEY (id), 
    FOREIGN KEY(user_id) REFERENCES users (id) ON DELETE CASCADE
);

CREATE INDEX ix_diagnostic_reports_created_at ON diagnostic_reports (created_at);

CREATE INDEX ix_diagnostic_reports_expires_at ON diagnostic_reports (expires_at);
