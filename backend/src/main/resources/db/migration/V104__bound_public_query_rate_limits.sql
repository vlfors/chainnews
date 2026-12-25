CREATE TABLE public_query_rate_buckets (
    shard SMALLINT NOT NULL,
    client_key BYTEA NOT NULL,
    overall_tokens DOUBLE PRECISION NOT NULL CHECK (overall_tokens BETWEEN 0 AND 20),
    event_tokens DOUBLE PRECISION NOT NULL CHECK (event_tokens BETWEEN 0 AND 5),
    chain_tokens DOUBLE PRECISION NOT NULL CHECK (chain_tokens BETWEEN 0 AND 10),
    accounted_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (shard, client_key),
    CHECK (octet_length(client_key) = 32),
    CHECK (shard = get_byte(client_key, 0))
);

-- Admission uses the database clock and locks one row for both quotas.
-- A shard lock is used only when allocating a new client, to bound stored keys.
CREATE FUNCTION consume_public_query_quota(p_client_key BYTEA, p_family TEXT)
RETURNS INTEGER
LANGUAGE plpgsql
AS $$
DECLARE
    client_shard SMALLINT := get_byte(p_client_key, 0);
    bucket public_query_rate_buckets%ROWTYPE;
    sampled_at TIMESTAMPTZ;
    elapsed DOUBLE PRECISION;
    available_overall DOUBLE PRECISION;
    available_events DOUBLE PRECISION;
    available_chains DOUBLE PRECISION;
    wait_seconds DOUBLE PRECISION;
BEGIN
    IF octet_length(p_client_key) <> 32
            OR p_family NOT IN ('EVENTS', 'CHAINS', 'CHAIN_DETAIL') THEN
        RAISE EXCEPTION 'Invalid public query quota inputs';
    END IF;

    SELECT * INTO bucket
    FROM public_query_rate_buckets
    WHERE shard = client_shard AND client_key = p_client_key
    FOR UPDATE;

    IF NOT FOUND THEN
        PERFORM pg_advisory_xact_lock(532019004, client_shard::INTEGER);

        SELECT * INTO bucket
        FROM public_query_rate_buckets
        WHERE shard = client_shard AND client_key = p_client_key
        FOR UPDATE;

        IF NOT FOUND THEN
            sampled_at := clock_timestamp();
            DELETE FROM public_query_rate_buckets
            WHERE shard = client_shard
                AND client_key IN (
                    SELECT client_key
                    FROM public_query_rate_buckets
                    WHERE shard = client_shard AND expires_at <= sampled_at
                    FOR UPDATE SKIP LOCKED
                );
            IF (SELECT COUNT(*) FROM public_query_rate_buckets WHERE shard = client_shard) >= 64 THEN
                RETURN -1;
            END IF;

            INSERT INTO public_query_rate_buckets (
                shard, client_key, overall_tokens, event_tokens, chain_tokens, accounted_at, expires_at
            ) VALUES (
                client_shard, p_client_key, 19,
                CASE WHEN p_family = 'EVENTS' THEN 4 ELSE 5 END,
                CASE WHEN p_family = 'CHAINS' THEN 9 ELSE 10 END,
                sampled_at, sampled_at + INTERVAL '10 minutes'
            );
            RETURN 0;
        END IF;
    END IF;

    sampled_at := GREATEST(clock_timestamp(), bucket.accounted_at);
    elapsed := EXTRACT(EPOCH FROM (sampled_at - bucket.accounted_at));
    available_overall := LEAST(20, bucket.overall_tokens + elapsed * 2);
    available_events := LEAST(5, bucket.event_tokens + elapsed * 0.5);
    available_chains := LEAST(10, bucket.chain_tokens + elapsed);
    wait_seconds := GREATEST(
        (1 - available_overall) / 2,
        CASE p_family
            WHEN 'EVENTS' THEN (1 - available_events) * 2
            WHEN 'CHAINS' THEN 1 - available_chains
            ELSE 0
        END
    );
    IF wait_seconds > 0 THEN
        RETURN CEIL(wait_seconds)::INTEGER;
    END IF;

    UPDATE public_query_rate_buckets
    SET overall_tokens = available_overall - 1,
        event_tokens = available_events - CASE WHEN p_family = 'EVENTS' THEN 1 ELSE 0 END,
        chain_tokens = available_chains - CASE WHEN p_family = 'CHAINS' THEN 1 ELSE 0 END,
        accounted_at = sampled_at,
        expires_at = sampled_at + INTERVAL '10 minutes'
    WHERE shard = client_shard AND client_key = p_client_key;

    RETURN 0;
END;
$$;
