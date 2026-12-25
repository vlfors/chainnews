ALTER TABLE articles DROP CONSTRAINT articles_extraction_failure_code_check;

ALTER TABLE articles ADD CONSTRAINT articles_extraction_failure_code_check
    CHECK (extraction_failure_code IS NULL OR extraction_failure_code IN (
        'PROVIDER_TIMEOUT',
        'TLS_FAILURE',
        'NETWORK_UNREACHABLE',
        'HTTP_4XX',
        'INVALID_RESPONSE',
        'PERSISTENCE_FAILED',
        'PROVIDER_FAILED',
        'PROVIDER_OUTCOME_UNKNOWN'
    ));
