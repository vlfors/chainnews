CREATE TABLE paid_budget_runs (
    run_id UUID PRIMARY KEY,
    label VARCHAR(128) NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('ACTIVE','STOPPED','CLOSED')),
    started_at TIMESTAMPTZ NOT NULL,
    deadline_at TIMESTAMPTZ NOT NULL,
    finished_at TIMESTAMPTZ,
    max_articles BIGINT NOT NULL CHECK (max_articles > 0),
    max_calls BIGINT NOT NULL CHECK (max_calls > 0),
    max_input_tokens BIGINT NOT NULL CHECK (max_input_tokens > 0),
    max_output_tokens BIGINT NOT NULL CHECK (max_output_tokens >= 0),
    max_concurrency BIGINT NOT NULL CHECK (max_concurrency > 0),
    max_usd NUMERIC(20,8),
    usd_safety_reserve NUMERIC(20,8) NOT NULL,
    allow_unverified_cost BOOLEAN NOT NULL,
    global_daily_enabled BOOLEAN NOT NULL,
    article_count BIGINT NOT NULL DEFAULT 0,
    admitted_calls BIGINT NOT NULL DEFAULT 0,
    settled_calls BIGINT NOT NULL DEFAULT 0,
    reserved_input_tokens BIGINT NOT NULL DEFAULT 0,
    reserved_output_tokens BIGINT NOT NULL DEFAULT 0,
    settled_input_tokens BIGINT NOT NULL DEFAULT 0,
    settled_output_tokens BIGINT NOT NULL DEFAULT 0,
    inflight_calls BIGINT NOT NULL DEFAULT 0,
    reserved_usd NUMERIC(20,8) NOT NULL DEFAULT 0,
    settled_usd NUMERIC(20,8) NOT NULL DEFAULT 0,
    provider_usd NUMERIC(20,8),
    reconciliation_difference_usd NUMERIC(20,8),
    reconciliation_difference_percent NUMERIC(20,8),
    reconciled_at TIMESTAMPTZ,
    cost_status VARCHAR(48) NOT NULL,
    stop_reason VARCHAR(96),
    stopped_by VARCHAR(128),
    stopped_at TIMESTAMPTZ,
    CHECK (max_usd IS NULL OR max_usd > 0),
    CHECK (usd_safety_reserve >= 0),
    CHECK (max_usd IS NULL OR usd_safety_reserve < max_usd)
);

CREATE TABLE paid_budget_control (
    singleton BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK (singleton),
    current_run_id UUID REFERENCES paid_budget_runs(run_id)
);
INSERT INTO paid_budget_control(singleton, current_run_id) VALUES (TRUE, NULL);

CREATE TABLE paid_budget_stage_usage (
    run_id UUID NOT NULL REFERENCES paid_budget_runs(run_id) ON DELETE CASCADE,
    stage VARCHAR(24) NOT NULL,
    max_calls BIGINT NOT NULL CHECK (max_calls > 0),
    max_input_tokens BIGINT NOT NULL CHECK (max_input_tokens > 0),
    max_output_tokens BIGINT NOT NULL CHECK (max_output_tokens >= 0),
    max_concurrency BIGINT NOT NULL CHECK (max_concurrency > 0),
    max_output_tokens_per_call INTEGER NOT NULL CHECK (max_output_tokens_per_call >= 0),
    admitted_calls BIGINT NOT NULL DEFAULT 0,
    settled_calls BIGINT NOT NULL DEFAULT 0,
    reserved_input_tokens BIGINT NOT NULL DEFAULT 0,
    reserved_output_tokens BIGINT NOT NULL DEFAULT 0,
    settled_input_tokens BIGINT NOT NULL DEFAULT 0,
    settled_output_tokens BIGINT NOT NULL DEFAULT 0,
    inflight_calls BIGINT NOT NULL DEFAULT 0,
    reserved_usd NUMERIC(20,8) NOT NULL DEFAULT 0,
    settled_usd NUMERIC(20,8) NOT NULL DEFAULT 0,
    PRIMARY KEY (run_id, stage),
    CHECK (max_output_tokens_per_call <= max_output_tokens)
);

CREATE TABLE paid_budget_prices (
    run_id UUID NOT NULL REFERENCES paid_budget_runs(run_id) ON DELETE CASCADE,
    provider VARCHAR(64) NOT NULL,
    model VARCHAR(256) NOT NULL,
    currency VARCHAR(3) NOT NULL,
    source VARCHAR(32) NOT NULL,
    observed_at TIMESTAMPTZ NOT NULL,
    input_per_million NUMERIC(20,8) NOT NULL CHECK (input_per_million >= 0),
    output_per_million NUMERIC(20,8) NOT NULL CHECK (output_per_million >= 0),
    cached_input_per_million NUMERIC(20,8) NOT NULL CHECK (cached_input_per_million >= 0),
    PRIMARY KEY (run_id, provider, model)
);

CREATE TABLE paid_budget_daily_usage (
    period_date DATE PRIMARY KEY,
    zone_id VARCHAR(64) NOT NULL,
    max_calls BIGINT NOT NULL CHECK (max_calls > 0),
    max_input_tokens BIGINT NOT NULL CHECK (max_input_tokens > 0),
    max_output_tokens BIGINT NOT NULL CHECK (max_output_tokens >= 0),
    max_concurrency BIGINT NOT NULL CHECK (max_concurrency > 0),
    admitted_calls BIGINT NOT NULL DEFAULT 0,
    settled_calls BIGINT NOT NULL DEFAULT 0,
    reserved_input_tokens BIGINT NOT NULL DEFAULT 0,
    reserved_output_tokens BIGINT NOT NULL DEFAULT 0,
    settled_input_tokens BIGINT NOT NULL DEFAULT 0,
    settled_output_tokens BIGINT NOT NULL DEFAULT 0,
    inflight_calls BIGINT NOT NULL DEFAULT 0
);

CREATE TABLE paid_budget_articles (
    run_id UUID NOT NULL REFERENCES paid_budget_runs(run_id) ON DELETE CASCADE,
    work_id VARCHAR(256) NOT NULL,
    admitted_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (run_id, work_id)
);

CREATE TABLE paid_budget_attempts (
    attempt_id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES paid_budget_runs(run_id),
    stage VARCHAR(24) NOT NULL,
    work_id VARCHAR(256) NOT NULL,
    semantic_attempt INTEGER NOT NULL CHECK (semantic_attempt > 0),
    provider_attempt INTEGER NOT NULL CHECK (provider_attempt > 0),
    kind VARCHAR(64) NOT NULL,
    provider VARCHAR(64) NOT NULL,
    provider_model VARCHAR(256) NOT NULL,
    state VARCHAR(32) NOT NULL CHECK (state IN (
        'RESERVED','DISPATCHED','SETTLED','OUTCOME_UNKNOWN','CANCELLED_BEFORE_DISPATCH'
    )),
    reserved_input_tokens BIGINT NOT NULL CHECK (reserved_input_tokens >= 0),
    reserved_output_tokens BIGINT NOT NULL CHECK (reserved_output_tokens >= 0),
    actual_input_tokens BIGINT,
    actual_output_tokens BIGINT,
    cached_input_tokens BIGINT,
    provider_request_id VARCHAR(256),
    reserved_usd NUMERIC(20,8),
    estimated_usd NUMERIC(20,8),
    global_period_date DATE,
    reserved_at TIMESTAMPTZ NOT NULL,
    reservation_expires_at TIMESTAMPTZ NOT NULL,
    dispatched_at TIMESTAMPTZ,
    settled_at TIMESTAMPTZ,
    failure_code VARCHAR(64),
    UNIQUE (run_id, stage, work_id, semantic_attempt, provider_attempt, kind)
);
CREATE INDEX paid_budget_attempts_recovery_idx
    ON paid_budget_attempts(state, reservation_expires_at);
CREATE INDEX paid_budget_attempts_run_stage_idx
    ON paid_budget_attempts(run_id, stage, reserved_at);

CREATE TABLE paid_budget_actions (
    action_id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES paid_budget_runs(run_id),
    action VARCHAR(32) NOT NULL,
    reason VARCHAR(256),
    actor VARCHAR(128) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX paid_budget_actions_run_idx ON paid_budget_actions(run_id, occurred_at);
