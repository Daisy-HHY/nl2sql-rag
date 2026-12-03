-- NL2SQL RAG Application System Database Schema (PostgreSQL 16)
-- Aligned with 方案文件/系统开发方案（SpringBoot+Vue3）.md & ADR-006
-- 10 tables with native JSONB columns for evidence & diagnostics audit

CREATE TABLE IF NOT EXISTS sys_user (
    id              BIGSERIAL PRIMARY KEY,
    username        VARCHAR(64)  NOT NULL UNIQUE,
    password_hash   VARCHAR(128) NOT NULL,
    display_name    VARCHAR(64)  NOT NULL,
    role            VARCHAR(16)  NOT NULL DEFAULT 'USER',
    status          SMALLINT     NOT NULL DEFAULT 1,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS ds_database (
    id              BIGSERIAL PRIMARY KEY,
    db_code         VARCHAR(64)  NOT NULL UNIQUE,
    db_name         VARCHAR(128) NOT NULL,
    db_type         VARCHAR(16)  NOT NULL,
    connection_ref  VARCHAR(255) NOT NULL,
    readonly_user   VARCHAR(64),
    description     VARCHAR(500),
    is_benchmark    SMALLINT     NOT NULL DEFAULT 0,
    status          SMALLINT     NOT NULL DEFAULT 1,
    last_synced_at  TIMESTAMPTZ,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS meta_table (
    id               BIGSERIAL PRIMARY KEY,
    database_id      BIGINT       NOT NULL REFERENCES ds_database(id) ON DELETE CASCADE,
    table_name       VARCHAR(128) NOT NULL,
    display_name     VARCHAR(128),
    raw_comment      VARCHAR(500),
    business_desc    TEXT,
    primary_key_cols VARCHAR(255),
    row_count_approx BIGINT,
    is_visible       SMALLINT     NOT NULL DEFAULT 1,
    embedding_json   JSONB,
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    UNIQUE (database_id, table_name)
);

CREATE TABLE IF NOT EXISTS meta_column (
    id                 BIGSERIAL PRIMARY KEY,
    database_id        BIGINT       NOT NULL REFERENCES ds_database(id) ON DELETE CASCADE,
    table_id           BIGINT       NOT NULL REFERENCES meta_table(id) ON DELETE CASCADE,
    column_name        VARCHAR(128) NOT NULL,
    data_type          VARCHAR(64)  NOT NULL,
    is_nullable        SMALLINT     NOT NULL DEFAULT 1,
    is_primary_key     SMALLINT     NOT NULL DEFAULT 0,
    display_name       VARCHAR(128),
    business_desc      VARCHAR(500),
    enum_dict_json     JSONB,
    sample_values_json JSONB,
    is_visible         SMALLINT     NOT NULL DEFAULT 1,
    embedding_json     JSONB,
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    UNIQUE (table_id, column_name)
);

CREATE INDEX IF NOT EXISTS idx_meta_column_db ON meta_column(database_id);

CREATE TABLE IF NOT EXISTS meta_relation (
    id          BIGSERIAL PRIMARY KEY,
    database_id BIGINT       NOT NULL REFERENCES ds_database(id) ON DELETE CASCADE,
    from_table  VARCHAR(128) NOT NULL,
    from_column VARCHAR(128) NOT NULL,
    to_table    VARCHAR(128) NOT NULL,
    to_column   VARCHAR(128) NOT NULL,
    cardinality VARCHAR(16)  NOT NULL DEFAULT 'N:1',
    source_type VARCHAR(16)  NOT NULL DEFAULT 'FOREIGN_KEY',
    description VARCHAR(255)
);

CREATE INDEX IF NOT EXISTS idx_meta_relation_db ON meta_relation(database_id);

CREATE TABLE IF NOT EXISTS kb_business_rule (
    id             BIGSERIAL PRIMARY KEY,
    database_id    BIGINT       NOT NULL REFERENCES ds_database(id) ON DELETE CASCADE,
    rule_name      VARCHAR(128) NOT NULL,
    keywords       VARCHAR(255),
    rule_content   TEXT         NOT NULL,
    related_tables VARCHAR(255),
    status         SMALLINT     NOT NULL DEFAULT 1,
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_kb_business_rule_db ON kb_business_rule(database_id);

CREATE TABLE IF NOT EXISTS kb_fewshot_example (
    id             BIGSERIAL PRIMARY KEY,
    dataset_split  VARCHAR(32) NOT NULL,
    source_db_code VARCHAR(64) NOT NULL,
    question       TEXT        NOT NULL,
    sql_text       TEXT        NOT NULL,
    schema_hint    TEXT,
    difficulty     VARCHAR(16),
    is_approved    SMALLINT    NOT NULL DEFAULT 0,
    embedding_json JSONB,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_kb_fewshot_split ON kb_fewshot_example(dataset_split);

CREATE TABLE IF NOT EXISTS kb_index_snapshot (
    id              BIGSERIAL PRIMARY KEY,
    database_id     BIGINT       REFERENCES ds_database(id) ON DELETE SET NULL,
    index_type      VARCHAR(16)  NOT NULL,
    version_tag     VARCHAR(64)  NOT NULL UNIQUE,
    embedding_model VARCHAR(128) NOT NULL,
    doc_count       INT          NOT NULL,
    index_path      VARCHAR(255) NOT NULL,
    is_active       SMALLINT     NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS query_record (
    id                      BIGSERIAL PRIMARY KEY,
    request_id              VARCHAR(64)  NOT NULL UNIQUE,
    user_id                 BIGINT       REFERENCES sys_user(id) ON DELETE SET NULL,
    database_id             BIGINT       NOT NULL REFERENCES ds_database(id) ON DELETE RESTRICT,
    question                TEXT         NOT NULL,
    final_status            VARCHAR(32)  NOT NULL,
    initial_sql             TEXT,
    final_sql               TEXT,
    status_message          TEXT,
    retrieved_evidence_json JSONB,
    used_evidence_json      JSONB,
    result_meta_json        JSONB,
    result_preview_json     JSONB,
    attempt_count           INT          NOT NULL DEFAULT 1,
    repaired                SMALLINT     NOT NULL DEFAULT 0,
    config_fingerprint      VARCHAR(64)  NOT NULL,
    model_name              VARCHAR(128) NOT NULL,
    prompt_tokens           INT          NOT NULL DEFAULT 0,
    completion_tokens       INT          NOT NULL DEFAULT 0,
    total_latency_ms        INT          NOT NULL DEFAULT 0,
    sql_exec_ms             INT          NOT NULL DEFAULT 0,
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_query_record_db_status ON query_record(database_id, final_status, created_at DESC);

CREATE TABLE IF NOT EXISTS query_attempt_log (
    id                BIGSERIAL PRIMARY KEY,
    query_id          BIGINT      NOT NULL REFERENCES query_record(id) ON DELETE CASCADE,
    attempt_no        INT         NOT NULL,
    candidate_sql     TEXT,
    validation_passed SMALLINT    NOT NULL DEFAULT 0,
    exec_passed       SMALLINT    NOT NULL DEFAULT 0,
    error_category    VARCHAR(32),
    diagnostic_msg    TEXT,
    prompt_tokens     INT         NOT NULL DEFAULT 0,
    completion_tokens INT         NOT NULL DEFAULT 0,
    latency_ms        INT         NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_query_attempt_query ON query_attempt_log(query_id, attempt_no);
