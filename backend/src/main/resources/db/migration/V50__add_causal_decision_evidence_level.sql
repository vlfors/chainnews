-- REL-56: evidence level behind each decision: HYPOTHESIZED (A), REPORTED (B, explicit source claim),
-- SUPPORTED (C, grounded mechanism). Derived from the verification report; NULL for decisions made before V50.
ALTER TABLE causal_decisions ADD COLUMN evidence_level VARCHAR(16)
    CONSTRAINT causal_decisions_evidence_level CHECK (evidence_level IN ('HYPOTHESIZED', 'REPORTED', 'SUPPORTED'));
