-- Spending per virtual key per month. Budget checks read the current month's row.
-- spent_usd is stored as TEXT so money keeps exact decimal values (a REAL column would round).
CREATE TABLE IF NOT EXISTS usage (
    virtual_key       TEXT    NOT NULL,
    month             TEXT    NOT NULL,            -- for example 2026-12
    spent_usd         TEXT    NOT NULL,
    requests          INTEGER NOT NULL DEFAULT 0,
    prompt_tokens     INTEGER NOT NULL DEFAULT 0,
    completion_tokens INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (virtual_key, month)
);

-- One row per data-plane request: the trace needed to debug traffic later.
CREATE TABLE IF NOT EXISTS request_log (
    id                INTEGER PRIMARY KEY AUTOINCREMENT,
    virtual_key       TEXT    NOT NULL,
    requested_model   TEXT    NOT NULL,            -- the alias or model the caller sent
    resolved_provider TEXT,                        -- for example alpha/alpha-small, null if rejected
    status            TEXT    NOT NULL,            -- ok, rejected_budget, upstream_error, ...
    prompt_tokens     INTEGER,
    completion_tokens INTEGER,
    cost_usd          TEXT,
    fallback          INTEGER,                     -- 1 when a backup provider answered
    latency_ms        INTEGER,
    route_reason      TEXT,                        -- why auto picked fast or smart, null for a fixed alias
    created_at        TEXT    NOT NULL             -- ISO-8601 timestamp in UTC
);

-- Semantic cache: saved answers. Each entry belongs to one virtual key and one model name,
-- so one team never gets another team's answer.
CREATE TABLE IF NOT EXISTS cache_entries (
    id                INTEGER PRIMARY KEY AUTOINCREMENT,
    virtual_key       TEXT    NOT NULL,
    model             TEXT    NOT NULL,            -- the alias or model the answer was created under
    prompt_embedding  TEXT    NOT NULL,            -- the question as numbers, comma-separated
    response          TEXT    NOT NULL,            -- the saved answer text
    prompt_tokens     INTEGER NOT NULL,
    completion_tokens INTEGER NOT NULL,
    hit_count         INTEGER NOT NULL DEFAULT 0,
    created_at        TEXT    NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_cache_entries_key_model ON cache_entries (virtual_key, model);

-- Tenants are the teams that own virtual keys. A key must belong to a tenant.
CREATE TABLE IF NOT EXISTS tenants (
    name              TEXT    PRIMARY KEY,
    created_at        TEXT    NOT NULL
);

-- Virtual keys as the admin API manages them. The seed file fills this table on the first start.
-- status is active or revoked. Revoked keys stay here so their request logs still have a key to point at.
CREATE TABLE IF NOT EXISTS virtual_keys (
    virtual_key            TEXT    PRIMARY KEY,
    team                   TEXT    NOT NULL,
    monthly_budget_usd     TEXT    NOT NULL,     -- money as text, the same as usage
    requests_per_minute    INTEGER NOT NULL,
    tokens_per_minute      INTEGER,
    model_allowlist        TEXT    NOT NULL,     -- comma-separated alias names
    semantic_cache_enabled INTEGER NOT NULL,
    similarity_threshold   REAL,
    status                 TEXT    NOT NULL,
    created_at             TEXT    NOT NULL
);

-- Model aliases such as fast and smart. targets is a comma-separated list of provider/model entries, in order.
CREATE TABLE IF NOT EXISTS model_aliases (
    alias                  TEXT    PRIMARY KEY,
    targets                TEXT    NOT NULL,
    updated_at             TEXT    NOT NULL
);
