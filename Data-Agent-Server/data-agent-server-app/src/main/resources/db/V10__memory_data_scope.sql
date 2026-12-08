-- Explicit database binding. Do not infer legacy bindings from free-form text.
ALTER TABLE ai_memory ADD COLUMN IF NOT EXISTS connection_id BIGINT;
ALTER TABLE ai_memory ADD COLUMN IF NOT EXISTS database_name VARCHAR(255);
ALTER TABLE ai_memory ADD COLUMN IF NOT EXISTS schema_name VARCHAR(255);
ALTER TABLE ai_memory ADD COLUMN IF NOT EXISTS working_memory_json TEXT;
CREATE INDEX IF NOT EXISTS idx_ai_memory_data_scope
    ON ai_memory (user_id, connection_id, database_name, schema_name, enable);
COMMENT ON COLUMN ai_memory.connection_id IS 'Database connection binding; unbound legacy non-preferences are restricted to origin conversation';
