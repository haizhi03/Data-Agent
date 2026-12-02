-- User-defined SQL snippets (DBX-style). Stored per user so they sync across devices.
CREATE TABLE IF NOT EXISTS sql_snippet (
    id          BIGSERIAL PRIMARY KEY,
    user_id     BIGINT NOT NULL,
    name        VARCHAR(100),
    trigger_key VARCHAR(64)  NOT NULL,
    template    TEXT          NOT NULL,
    enabled     BOOLEAN       NOT NULL DEFAULT TRUE,
    sort_order  INTEGER       NOT NULL DEFAULT 0,
    created_at  TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_sql_snippet_user_trigger
    ON sql_snippet (user_id, trigger_key);

COMMENT ON COLUMN sql_snippet.user_id IS 'Associated system user ID, references sys_users.id';
COMMENT ON COLUMN sql_snippet.name IS 'Display name shown in the completion list';
COMMENT ON COLUMN sql_snippet.trigger_key IS 'Prefix that matches the completion candidate; normalized to lowercase';
COMMENT ON COLUMN sql_snippet.template IS 'SQL body inserted on accept; uses ${n:default} placeholder syntax';
COMMENT ON COLUMN sql_snippet.sort_order IS 'Ordering hint within a user snippet list';
