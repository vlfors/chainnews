-- REL-69: indexed fields of the self-contained verdict. Legacy reviews stay on contract 1.
ALTER TABLE causal_model_reviews
    ADD COLUMN contract_version INTEGER NOT NULL DEFAULT 1,
    ADD COLUMN evidence_level VARCHAR(16),
    ADD COLUMN direction VARCHAR(16),
    ADD CONSTRAINT causal_model_reviews_contract_version CHECK (contract_version IN (1, 2)),
    ADD CONSTRAINT causal_model_reviews_final_verdict CHECK (
        (contract_version = 1 AND evidence_level IS NULL AND direction IS NULL)
        OR (contract_version = 2 AND evidence_level IN ('REPORTED', 'SUPPORTED', 'HYPOTHESIZED')
            AND direction IN ('FORWARD', 'REVERSE', 'COMMON_CAUSE', 'UNRESOLVED'))
    );

-- REL-72: class signatures. Retrieval is overlap of these arrays, not article cosine.
CREATE TABLE impact_signatures (
    event_id UUID PRIMARY KEY,
    generator_version VARCHAR(80) NOT NULL,
    classes TEXT[] NOT NULL,
    direction VARCHAR(32) NOT NULL,
    mechanisms TEXT[] NOT NULL,
    horizon VARCHAR(32) NOT NULL,
    evidence_fingerprint CHAR(64) NOT NULL,
    signature_fingerprint CHAR(64) NOT NULL,
    generated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT impact_signatures_classes CHECK (cardinality(classes) > 0)
);

CREATE TABLE exposure_signatures (
    event_id UUID PRIMARY KEY,
    generator_version VARCHAR(80) NOT NULL,
    classes TEXT[] NOT NULL,
    direction VARCHAR(32) NOT NULL,
    mechanisms TEXT[] NOT NULL,
    horizon VARCHAR(32) NOT NULL,
    evidence_fingerprint CHAR(64) NOT NULL,
    signature_fingerprint CHAR(64) NOT NULL,
    generated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT exposure_signatures_classes CHECK (cardinality(classes) > 0)
);

CREATE INDEX impact_signatures_classes_idx ON impact_signatures USING GIN (classes);
CREATE INDEX exposure_signatures_classes_idx ON exposure_signatures USING GIN (classes);

CREATE TABLE impact_signature_jobs (
    event_id UUID NOT NULL,
    role VARCHAR(16) NOT NULL,
    facts_fingerprint CHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempt_count INTEGER NOT NULL,
    available_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (event_id, role),
    CONSTRAINT impact_signature_jobs_role CHECK (role IN ('IMPACT', 'EXPOSURE')),
    CONSTRAINT impact_signature_jobs_status CHECK (status IN ('PENDING', 'DONE', 'FAILED'))
);

ALTER TABLE candidate_selection_results DROP CONSTRAINT candidate_selection_origin;
ALTER TABLE candidate_selection_results ADD CONSTRAINT candidate_selection_origin CHECK (
    origin IN ('SEARCH', 'ARTICLE_CLAIM', 'SEARCH+ARTICLE_CLAIM', 'PROPOSITION', 'UNKNOWN_TIME',
        'IMPACT_EXPOSURE', 'SEARCH+IMPACT_EXPOSURE', 'ARTICLE_CLAIM+IMPACT_EXPOSURE',
        'SEARCH+ARTICLE_CLAIM+IMPACT_EXPOSURE', 'PROPOSITION+IMPACT_EXPOSURE', 'UNKNOWN_TIME+IMPACT_EXPOSURE')
);

ALTER TABLE relation_hypothesis_discoveries DROP CONSTRAINT relation_hypothesis_discoveries_origin;
ALTER TABLE relation_hypothesis_discoveries ADD CONSTRAINT relation_hypothesis_discoveries_origin CHECK (
    origin IN ('SEARCH', 'ARTICLE_CLAIM', 'SEARCH+ARTICLE_CLAIM', 'PROPOSITION', 'UNKNOWN_TIME',
        'IMPACT_EXPOSURE', 'SEARCH+IMPACT_EXPOSURE', 'ARTICLE_CLAIM+IMPACT_EXPOSURE',
        'SEARCH+ARTICLE_CLAIM+IMPACT_EXPOSURE', 'PROPOSITION+IMPACT_EXPOSURE', 'UNKNOWN_TIME+IMPACT_EXPOSURE')
);
