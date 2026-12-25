CREATE FUNCTION pg_temp.public_chain_id(value INTEGER) RETURNS UUID LANGUAGE SQL IMMUTABLE AS $$
    SELECT ('532852f9-0a76-4897-8e0d-' || lpad(value::text, 12, '0'))::uuid;
$$;

CREATE FUNCTION pg_temp.public_chain_seed_leg(cause INTEGER, effect INTEGER, leg INTEGER)
RETURNS VOID LANGUAGE plpgsql AS $$
DECLARE
    from_id UUID := pg_temp.public_chain_id(cause);
    to_id UUID := pg_temp.public_chain_id(effect);
    hypothesis UUID := pg_temp.public_chain_id(100 + leg);
    candidate UUID := pg_temp.public_chain_id(200 + leg);
    review UUID := pg_temp.public_chain_id(300 + leg);
    decision UUID := pg_temp.public_chain_id(400 + leg);
    analysis UUID := pg_temp.public_chain_id(500 + leg);
    mention UUID := pg_temp.public_chain_id(600 + leg);
    article UUID := pg_temp.public_chain_id(700 + leg);
    evidence TEXT := repeat(md5(leg::text), 2);
    manifest JSONB := jsonb_build_object('fingerprint', repeat('a', 64),
                     'provenance', jsonb_build_object('activeProfiles', jsonb_build_array('prod')));
BEGIN
    INSERT INTO relation_hypotheses
        (hypothesis_id, source_event_id, target_event_id, relation_family, status, revision, created_at, updated_at)
    VALUES (hypothesis, from_id, to_id, 'INFLUENCE', 'ACCEPTED', 1, now(), now());
    INSERT INTO causal_model_reviews
        (review_id, hypothesis_id, candidate_id, analysis_id, model_tier, model, prompt_version, schema_version,
         input_fingerprint, outcome, escalation_reason_codes, decision_reason_codes, hard_block_codes, result,
         reviewed_at, correlation_id, causation_id, contract_version, evidence_level, direction, review_key)
    VALUES (review, hypothesis, candidate, analysis, 'TERRA', 'fixture', 'v1', 'v1', repeat('b', 64), 'LLM_ACCEPT',
            '[]', '[]', '[]', jsonb_build_object('finalAdjudication', jsonb_build_object(
                'caseEvidenceIds', jsonb_build_array(evidence), 'directionEvidenceIds', jsonb_build_array(evidence),
                'mechanismSteps', jsonb_build_array(jsonb_build_object(
                    'supportBasis', 'CASE_EVIDENCE', 'evidenceIds', jsonb_build_array(evidence))))),
            now(), review, review, 2, 'SUPPORTED', 'FORWARD', repeat('b', 64));
    INSERT INTO causal_decisions
        (decision_id, hypothesis_id, decision_version, analysis_id, candidate_id, target_generation, outcome,
         accepted_relation_type, authority, reason_codes, support_profile, support_score, verification_policy_version,
         scoring_policy_version, decision_policy_version, input_fingerprint, decided_at, review_id,
         evidence_level, runtime_manifest, runtime_manifest_fingerprint)
    VALUES (decision, hypothesis, 1, analysis, candidate, 1, 'ACCEPT', 'CAUSES', 'LLM', '["LLM_ACCEPTED"]',
            '{"scoringPolicyVersion":"v1","supportScore":0.8}', 0.8, 'v1', 'v1', 'v1', repeat('b', 64), now(), review,
            'SUPPORTED', manifest, repeat('a', 64));
    UPDATE relation_hypotheses
    SET latest_decision_id = decision, latest_decision_version = 1, latest_material_generation = 1,
        latest_material_fingerprint = repeat('b', 64)
    WHERE hypothesis_id = hypothesis;
    INSERT INTO causal_model_review_applications
        (review_id, hypothesis_id, prior_decision_id, outcome, recorded_at, runtime_manifest, runtime_manifest_fingerprint)
    VALUES (review, hypothesis, decision, 'APPLIED', now(), manifest, repeat('a', 64));
    INSERT INTO relation_evidence_refs
        (analysis_id, verification_policy_version, evidence_id, evidence_role, position, target_kind, target_ref,
         hypothesis_id, decision_id, event_id, article_id, mention_id, publisher_key, provenance_fingerprint,
         assertion_mode, strength, resolution_status)
    VALUES (analysis, 'v1', evidence, 'MECHANISM_STATEMENT', 'SUPPORTS', 'RELATION', hypothesis::text,
            hypothesis, decision, from_id, article, mention, 'fixture', evidence, 'EXPLICIT', 'STRONG', 'RESOLVED_EXACT');
END;
$$;

CREATE FUNCTION pg_temp.public_chain_publish_leg(leg INTEGER) RETURNS VOID LANGUAGE plpgsql AS $$
DECLARE
    hypothesis UUID := pg_temp.public_chain_id(100 + leg);
    decision UUID := pg_temp.public_chain_id(400 + leg);
    relation UUID := pg_temp.public_chain_id(800 + leg);
BEGIN
    INSERT INTO event_relation_versions
        (relation_id, relation_version, hypothesis_id, source_event_id, target_event_id, relation_type, status,
         decision_id, decision_version, analysis_id, target_generation, support_score, scoring_policy_version,
         decision_policy_version, valid_from, change_cause, created_at)
    SELECT relation, 1, h.hypothesis_id, h.source_event_id, h.target_event_id, 'CAUSES', 'ACTIVE',
           d.decision_id, d.decision_version, d.analysis_id, 1, 0.8, 'v1', 'v1', now(), 'DECISION', now()
    FROM relation_hypotheses h JOIN causal_decisions d ON d.decision_id = h.latest_decision_id
    WHERE h.hypothesis_id = hypothesis;
    INSERT INTO event_relations
        (relation_id, relation_version, hypothesis_id, source_event_id, target_event_id, relation_type, status,
         decision_id, decision_version, analysis_id, target_generation, support_score, scoring_policy_version,
         decision_policy_version, valid_from, updated_at)
    SELECT relation_id, relation_version, hypothesis_id, source_event_id, target_event_id, relation_type, status,
           decision_id, decision_version, analysis_id, target_generation, support_score, scoring_policy_version,
           decision_policy_version, valid_from, now()
    FROM event_relation_versions WHERE relation_id = relation;
    INSERT INTO relation_publication_state_current
        (hypothesis_id, state_version, state, decision_id, relation_version, material_generation, updated_at)
    VALUES (hypothesis, 1, 'ACTIVE', decision, 1, 1, statement_timestamp());
END;
$$;

SELECT pg_temp.public_chain_seed_leg(1, 2, 1);
SELECT pg_temp.public_chain_seed_leg(2, 3, 2);
SELECT pg_temp.public_chain_seed_leg(1, 4, 3);
SELECT pg_temp.public_chain_seed_leg(4, 3, 4);
SELECT pg_temp.public_chain_publish_leg(1);
SELECT pg_temp.public_chain_publish_leg(3);
SELECT pg_temp.public_chain_publish_leg(4);
