-- Ported from Alembic revision 0001_initial_schema (generated via `alembic upgrade --sql`)

CREATE TABLE users (
    id INTEGER NOT NULL, 
    nickname VARCHAR(100) NOT NULL, 
    email VARCHAR(255), 
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    PRIMARY KEY (id)
);

CREATE TABLE social_accounts (
    id INTEGER NOT NULL, 
    user_id INTEGER NOT NULL, 
    provider VARCHAR(20) NOT NULL, 
    provider_user_id VARCHAR(255) NOT NULL, 
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    PRIMARY KEY (id), 
    FOREIGN KEY(user_id) REFERENCES users (id) ON DELETE CASCADE, 
    CONSTRAINT uq_social_provider_uid UNIQUE (provider, provider_user_id)
);

CREATE INDEX ix_social_accounts_user_id ON social_accounts (user_id);

CREATE TABLE refresh_tokens (
    id INTEGER NOT NULL, 
    user_id INTEGER NOT NULL, 
    token_hash VARCHAR(128) NOT NULL, 
    expires_at DATETIME NOT NULL, 
    revoked_at DATETIME, 
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    PRIMARY KEY (id), 
    FOREIGN KEY(user_id) REFERENCES users (id) ON DELETE CASCADE, 
    UNIQUE (token_hash)
);

CREATE INDEX ix_refresh_tokens_user_id ON refresh_tokens (user_id);

CREATE TABLE households (
    id INTEGER NOT NULL, 
    name VARCHAR(100) NOT NULL, 
    created_by INTEGER NOT NULL, 
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    PRIMARY KEY (id), 
    FOREIGN KEY(created_by) REFERENCES users (id)
);

CREATE TABLE household_members (
    id INTEGER NOT NULL, 
    household_id INTEGER NOT NULL, 
    user_id INTEGER NOT NULL, 
    role VARCHAR(20) NOT NULL, 
    joined_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    PRIMARY KEY (id), 
    FOREIGN KEY(household_id) REFERENCES households (id) ON DELETE CASCADE, 
    FOREIGN KEY(user_id) REFERENCES users (id) ON DELETE CASCADE, 
    CONSTRAINT uq_household_member UNIQUE (household_id, user_id)
);

CREATE INDEX ix_household_members_household_id ON household_members (household_id);

CREATE INDEX ix_household_members_user_id ON household_members (user_id);

CREATE TABLE invite_codes (
    id INTEGER NOT NULL, 
    household_id INTEGER NOT NULL, 
    code VARCHAR(16) NOT NULL, 
    created_by INTEGER NOT NULL, 
    expires_at DATETIME NOT NULL, 
    max_uses INTEGER NOT NULL, 
    used_count INTEGER NOT NULL, 
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    PRIMARY KEY (id), 
    FOREIGN KEY(created_by) REFERENCES users (id), 
    FOREIGN KEY(household_id) REFERENCES households (id) ON DELETE CASCADE, 
    UNIQUE (code)
);

CREATE INDEX ix_invite_codes_household_id ON invite_codes (household_id);

CREATE TABLE storage_locations (
    id INTEGER NOT NULL, 
    household_id INTEGER NOT NULL, 
    parent_id INTEGER, 
    name VARCHAR(100) NOT NULL, 
    storage_type VARCHAR(30) NOT NULL, 
    icon VARCHAR(50), 
    sort_order INTEGER NOT NULL, 
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    PRIMARY KEY (id), 
    FOREIGN KEY(household_id) REFERENCES households (id) ON DELETE CASCADE, 
    FOREIGN KEY(parent_id) REFERENCES storage_locations (id) ON DELETE CASCADE
);

CREATE INDEX ix_storage_locations_tree ON storage_locations (household_id, parent_id, sort_order);

CREATE TABLE items (
    id INTEGER NOT NULL, 
    household_id INTEGER NOT NULL, 
    location_id INTEGER NOT NULL, 
    name VARCHAR(150) NOT NULL, 
    category VARCHAR(30) NOT NULL, 
    quantity NUMERIC(10, 2) NOT NULL, 
    unit VARCHAR(30) NOT NULL, 
    expiry_date DATE, 
    expiry_type VARCHAR(20) NOT NULL, 
    status VARCHAR(20) NOT NULL, 
    memo VARCHAR(500), 
    created_by INTEGER NOT NULL, 
    updated_by INTEGER NOT NULL, 
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    PRIMARY KEY (id), 
    FOREIGN KEY(created_by) REFERENCES users (id), 
    FOREIGN KEY(household_id) REFERENCES households (id) ON DELETE CASCADE, 
    FOREIGN KEY(location_id) REFERENCES storage_locations (id) ON DELETE CASCADE, 
    FOREIGN KEY(updated_by) REFERENCES users (id)
);

CREATE INDEX ix_items_household_expiry ON items (household_id, status, expiry_date);

CREATE INDEX ix_items_household_location ON items (household_id, location_id, status);

CREATE TABLE activity_logs (
    id INTEGER NOT NULL, 
    household_id INTEGER NOT NULL, 
    actor_user_id INTEGER NOT NULL, 
    entity_type VARCHAR(20) NOT NULL, 
    entity_id INTEGER NOT NULL, 
    action_type VARCHAR(20) NOT NULL, 
    detail_json TEXT, 
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    PRIMARY KEY (id), 
    FOREIGN KEY(actor_user_id) REFERENCES users (id), 
    FOREIGN KEY(household_id) REFERENCES households (id) ON DELETE CASCADE
);

CREATE INDEX ix_activity_logs_household_created ON activity_logs (household_id, created_at);
