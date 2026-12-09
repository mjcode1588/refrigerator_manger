-- Ported from Alembic revision 0011_add_ai_usage_logs (generated via `alembic upgrade --sql`)

CREATE TABLE ai_usage_logs (
    id INTEGER NOT NULL, 
    household_id INTEGER, 
    recommendation_id INTEGER, 
    provider VARCHAR(32) NOT NULL, 
    model_name VARCHAR(64) NOT NULL, 
    task_role VARCHAR(32) NOT NULL, 
    input_tokens INTEGER DEFAULT '0' NOT NULL, 
    output_tokens INTEGER DEFAULT '0' NOT NULL, 
    total_tokens INTEGER DEFAULT '0' NOT NULL, 
    search_calls INTEGER DEFAULT '0' NOT NULL, 
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP NOT NULL, 
    PRIMARY KEY (id), 
    FOREIGN KEY(household_id) REFERENCES households (id) ON DELETE SET NULL, 
    FOREIGN KEY(recommendation_id) REFERENCES menu_recommendations (id) ON DELETE SET NULL
);

CREATE INDEX ix_ai_usage_logs_provider_created ON ai_usage_logs (provider, created_at);

CREATE INDEX ix_ai_usage_logs_household_created ON ai_usage_logs (household_id, created_at);

CREATE INDEX ix_ai_usage_logs_recommendation ON ai_usage_logs (recommendation_id);
