-- A stronger model may adjudicate a deferred policy decision. The original policy decision and
-- its verification report remain immutable; the LLM creates the next decision version.
ALTER TABLE causal_decisions DROP CONSTRAINT causal_decisions_authority;
ALTER TABLE causal_decisions ADD CONSTRAINT causal_decisions_authority
    CHECK (authority IN ('POLICY', 'LLM', 'HUMAN'));
