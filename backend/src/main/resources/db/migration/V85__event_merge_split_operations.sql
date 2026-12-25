-- REL-118: versioned merge/split intent with independently resumable delivery progress.

CREATE TABLE event_reconciliation_operation_versions (
    operation_id UUID NOT NULL,
    operation_version BIGINT NOT NULL,
    kind VARCHAR(16) NOT NULL,
    reason_code VARCHAR(100) NOT NULL,
    policy_version VARCHAR(150) NOT NULL,
    operation_fingerprint CHAR(64) NOT NULL,
    move_count INTEGER NOT NULL,
    snapshot JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (operation_id, operation_version),
    CONSTRAINT event_reconciliation_version_positive CHECK (operation_version > 0),
    CONSTRAINT event_reconciliation_kind CHECK (kind IN ('MERGE', 'SPLIT')),
    CONSTRAINT event_reconciliation_reason_not_blank CHECK (btrim(reason_code) <> ''),
    CONSTRAINT event_reconciliation_policy_not_blank CHECK (btrim(policy_version) <> ''),
    CONSTRAINT event_reconciliation_hash CHECK (operation_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT event_reconciliation_moves_positive CHECK (move_count > 0),
    CONSTRAINT event_reconciliation_snapshot_object CHECK (jsonb_typeof(snapshot) = 'object')
);

CREATE TABLE event_reconciliation_moves (
    operation_id UUID NOT NULL,
    operation_version BIGINT NOT NULL,
    position INTEGER NOT NULL,
    mention_id UUID NOT NULL REFERENCES event_mentions(id),
    from_event_id UUID NOT NULL REFERENCES events(id),
    to_event_id UUID NOT NULL REFERENCES events(id),
    PRIMARY KEY (operation_id, operation_version, position),
    UNIQUE (operation_id, operation_version, mention_id),
    FOREIGN KEY (operation_id, operation_version)
        REFERENCES event_reconciliation_operation_versions(operation_id, operation_version),
    CONSTRAINT event_reconciliation_move_position CHECK (position > 0),
    CONSTRAINT event_reconciliation_move_direction CHECK (from_event_id <> to_event_id)
);

CREATE TABLE event_reconciliation_operations (
    operation_id UUID PRIMARY KEY,
    operation_version BIGINT NOT NULL,
    kind VARCHAR(16) NOT NULL,
    reason_code VARCHAR(100) NOT NULL,
    policy_version VARCHAR(150) NOT NULL,
    operation_fingerprint CHAR(64) NOT NULL,
    move_count INTEGER NOT NULL,
    completed_moves INTEGER NOT NULL DEFAULT 0,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attempt_count INTEGER NOT NULL DEFAULT 0,
    last_error_code VARCHAR(200),
    lock_token UUID,
    locked_until TIMESTAMPTZ,
    correlation_id UUID NOT NULL,
    causation_id UUID NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (operation_id, operation_version)
        REFERENCES event_reconciliation_operation_versions(operation_id, operation_version),
    CONSTRAINT event_reconciliation_current_status CHECK (status IN ('PENDING', 'RUNNING', 'COMPLETED')),
    CONSTRAINT event_reconciliation_current_progress CHECK (
        completed_moves >= 0 AND completed_moves <= move_count
        AND ((status = 'COMPLETED') = (completed_moves = move_count))),
    CONSTRAINT event_reconciliation_current_attempt CHECK (attempt_count >= 0),
    CONSTRAINT event_reconciliation_current_lock CHECK (
        (status = 'RUNNING' AND lock_token IS NOT NULL AND locked_until IS NOT NULL)
        OR (status <> 'RUNNING' AND lock_token IS NULL AND locked_until IS NULL))
);

CREATE INDEX event_reconciliation_operations_work_idx
    ON event_reconciliation_operations(updated_at, operation_id) WHERE status <> 'COMPLETED';

CREATE TRIGGER event_reconciliation_operation_versions_immutable
    BEFORE UPDATE OR DELETE ON event_reconciliation_operation_versions
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();

CREATE TRIGGER event_reconciliation_moves_immutable
    BEFORE UPDATE OR DELETE ON event_reconciliation_moves
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();
