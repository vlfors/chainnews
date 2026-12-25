-- Bounded extraction failure observed when a news.received record is dead-lettered.
-- The code is an allow-listed token. Exception text, prompts and provider bodies stay out of the row.

ALTER TABLE articles
    ADD COLUMN extraction_failure_code VARCHAR(32),
    ADD COLUMN extraction_failure_attempts INTEGER;

ALTER TABLE articles
    ADD CONSTRAINT articles_extraction_failure_code_check
        CHECK (extraction_failure_code IS NULL OR extraction_failure_code IN (
            'PROVIDER_TIMEOUT',
            'TLS_FAILURE',
            'NETWORK_UNREACHABLE',
            'HTTP_4XX',
            'INVALID_RESPONSE',
            'PERSISTENCE_FAILED',
            'PROVIDER_FAILED'
        )),
    ADD CONSTRAINT articles_extraction_failure_attempts_check
        CHECK (extraction_failure_attempts IS NULL OR extraction_failure_attempts BETWEEN 1 AND 1000),
    ADD CONSTRAINT articles_extraction_failure_pair_check
        CHECK (
            (extraction_failure_code IS NULL AND extraction_failure_attempts IS NULL)
            OR (extraction_failure_code IS NOT NULL AND extraction_failure_attempts IS NOT NULL)
        );
