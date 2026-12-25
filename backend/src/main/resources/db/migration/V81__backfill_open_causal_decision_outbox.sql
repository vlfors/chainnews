-- REL-126: decisions completed before the production validation consumer was deployed
-- must enter the same durable outbox path as newly completed decisions. Validation
-- rechecks current input and publication policy, so stale/non-publishable history is
-- recorded but cannot create a canonical relation or a Neo4j edge.
INSERT INTO outbox_events(
    event_id, aggregate_type, aggregate_id, aggregate_version, event_type, topic,
    partition_key, correlation_id, causation_id, schema_version, payload, status,
    attempt_count, available_at, created_at)
SELECT generated.event_id,
       'OPEN_CAUSAL_DECISION', decision.analysis_id, 1,
       'causal-open-decision.completed', 'causal-open-decision.completed.v1',
       decision.hypothesis_id::text, decision.hypothesis_id, review.review_id, 1,
       jsonb_build_object(
           'messageId', generated.event_id,
           'schemaVersion', 1,
           'analysisId', decision.analysis_id,
           'openHypothesisId', decision.hypothesis_id,
           'correlationId', decision.hypothesis_id,
           'causationId', review.review_id,
           'decidedAt', decision.decided_at),
       'PENDING', 0, decision.decided_at, decision.decided_at
FROM causal_open_decisions decision
JOIN causal_open_model_reviews review
  ON review.analysis_id=decision.analysis_id
 AND review.tier=decision.authoritative_tier
CROSS JOIN LATERAL (
    SELECT (
        substr(hash.value, 1, 8) || '-' || substr(hash.value, 9, 4) || '-' ||
        substr(hash.value, 13, 4) || '-' || substr(hash.value, 17, 4) || '-' ||
        substr(hash.value, 21, 12)
    )::uuid AS event_id
    FROM (SELECT md5('causal-open-decision.completed.v1|' || decision.analysis_id::text) AS value) hash
) generated
ON CONFLICT (aggregate_type, aggregate_id, event_type, aggregate_version) DO NOTHING;
