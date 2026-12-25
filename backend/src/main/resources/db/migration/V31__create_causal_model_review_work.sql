-- Mutable lease state is intentionally separate from the immutable review request/audit records.
CREATE TABLE causal_model_review_work (
    request_id UUID PRIMARY KEY REFERENCES causal_model_review_requests (request_id),
    status VARCHAR(16) NOT NULL,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    available_at TIMESTAMPTZ NOT NULL,
    claimed_until TIMESTAMPTZ,
    last_error_code VARCHAR(64),
    completed_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT causal_model_review_work_status CHECK (status IN ('PENDING', 'CLAIMED', 'COMPLETED', 'FAILED')),
    CONSTRAINT causal_model_review_work_attempts CHECK (attempt_count >= 0),
    CONSTRAINT causal_model_review_work_completed CHECK ((status = 'COMPLETED') = (completed_at IS NOT NULL))
);

CREATE INDEX causal_model_review_work_ready_idx
    ON causal_model_review_work (available_at, request_id)
    WHERE status = 'PENDING';

CREATE FUNCTION causal_model_review_request_enqueue() RETURNS trigger AS $$
BEGIN
    IF NEW.status = 'PENDING' THEN
        INSERT INTO causal_model_review_work (request_id, status, available_at, updated_at)
        VALUES (NEW.request_id, 'PENDING', NEW.requested_at, NEW.requested_at);
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER causal_model_review_request_enqueue
    AFTER INSERT ON causal_model_review_requests
    FOR EACH ROW EXECUTE FUNCTION causal_model_review_request_enqueue();
