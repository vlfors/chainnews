-- Publication of a mediated path requires independent active decisions for every step.
-- Membership and evidence refer to one exact version of an immutable path.
CREATE TABLE public_causal_chain_versions (
    path_id UUID NOT NULL,
    path_version BIGINT NOT NULL,
    source_event_id UUID NOT NULL,
    target_event_id UUID NOT NULL,
    step_count INTEGER NOT NULL CHECK (step_count BETWEEN 2 AND 4),
    first_published_at TIMESTAMPTZ,
    PRIMARY KEY (path_id, path_version),
    FOREIGN KEY (path_id, path_version) REFERENCES mediated_causal_path_versions(path_id, path_version)
);

CREATE TABLE public_causal_chain_first_publication (
    path_id UUID PRIMARY KEY,
    first_published_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE public_causal_chain_members (
    path_id UUID NOT NULL,
    path_version BIGINT NOT NULL,
    event_id UUID NOT NULL,
    position INTEGER NOT NULL CHECK (position BETWEEN 0 AND 4),
    role VARCHAR(16) NOT NULL,
    first_published_at TIMESTAMPTZ,
    PRIMARY KEY (path_id, path_version, position),
    UNIQUE (path_id, path_version, event_id),
    FOREIGN KEY (path_id, path_version) REFERENCES public_causal_chain_versions(path_id, path_version),
    CHECK ((position = 0 AND role = 'SOURCE') OR (position > 0 AND role IN ('INTERMEDIATE', 'TARGET')))
);

CREATE TABLE public_causal_chain_legs (
    path_id UUID NOT NULL,
    path_version BIGINT NOT NULL,
    position INTEGER NOT NULL CHECK (position BETWEEN 1 AND 4),
    source_event_id UUID NOT NULL,
    target_event_id UUID NOT NULL,
    decision_id UUID NOT NULL REFERENCES causal_decisions(decision_id),
    decision_version BIGINT NOT NULL,
    PRIMARY KEY (path_id, path_version, position),
    FOREIGN KEY (path_id, path_version) REFERENCES public_causal_chain_versions(path_id, path_version)
);

CREATE TABLE public_causal_chain_evidence (
    path_id UUID NOT NULL,
    path_version BIGINT NOT NULL,
    position INTEGER NOT NULL,
    evidence_id TEXT NOT NULL,
    mention_id UUID NOT NULL,
    article_id UUID NOT NULL,
    event_id UUID,
    PRIMARY KEY (path_id, path_version, position, evidence_id),
    FOREIGN KEY (path_id, path_version, position)
        REFERENCES public_causal_chain_legs(path_id, path_version, position)
);

CREATE INDEX public_causal_chain_catalog_order
    ON public_causal_chain_versions(first_published_at DESC, path_id DESC) WHERE first_published_at IS NOT NULL;
CREATE INDEX public_causal_chain_source_order
    ON public_causal_chain_versions(source_event_id, first_published_at DESC, path_id DESC)
    WHERE first_published_at IS NOT NULL;
CREATE INDEX public_causal_chain_target_order
    ON public_causal_chain_versions(target_event_id, first_published_at DESC, path_id DESC)
    WHERE first_published_at IS NOT NULL;
CREATE INDEX public_causal_chain_member_order
    ON public_causal_chain_members(event_id, first_published_at DESC, path_id DESC)
    WHERE first_published_at IS NOT NULL;
CREATE INDEX public_causal_chain_legs_by_decision ON public_causal_chain_legs(decision_id);

-- Existing review completion step payloads may contain only fallback references. Resolve the actual
-- supporting evidence from the immutable adjudication and require one exact case reference per ID.
CREATE FUNCTION public_causal_chain_review_proofs(
    requested_review UUID, requested_candidate UUID, cause_event UUID, effect_event UUID
) RETURNS TABLE (
    decision_id UUID, decision_version BIGINT, evidence_id TEXT, mention_id UUID, article_id UUID, event_id UUID
) LANGUAGE SQL STABLE AS $$
    WITH verified AS (
        SELECT decision.decision_id, decision.decision_version, decision.hypothesis_id,
               decision.analysis_id, decision.verification_policy_version,
               review.result -> 'finalAdjudication' AS adjudication
        FROM causal_decisions decision
        JOIN relation_hypotheses hypothesis ON hypothesis.hypothesis_id = decision.hypothesis_id
        JOIN causal_model_reviews review ON review.review_id = decision.review_id
        JOIN causal_model_review_applications audit ON audit.review_id = review.review_id
        WHERE review.review_id = requested_review AND review.candidate_id = requested_candidate
          AND review.hypothesis_id = hypothesis.hypothesis_id AND audit.hypothesis_id = hypothesis.hypothesis_id
          AND review.analysis_id = decision.analysis_id AND decision.candidate_id = requested_candidate
          AND hypothesis.source_event_id = cause_event AND hypothesis.target_event_id = effect_event
          AND hypothesis.latest_decision_id = decision.decision_id
          AND decision.target_generation >= hypothesis.latest_material_generation
          AND decision.outcome = 'ACCEPT' AND decision.evidence_level = 'SUPPORTED'
          AND decision.authority = 'LLM' AND audit.outcome = 'APPLIED'
          AND review.contract_version = 2 AND review.review_key IS NOT NULL
          AND review.model_tier IN ('TERRA', 'SOL') AND review.outcome = 'LLM_ACCEPT'
          AND review.direction = 'FORWARD' AND review.evidence_level = 'SUPPORTED'
          AND decision.runtime_manifest_fingerprint = audit.runtime_manifest_fingerprint
          AND jsonb_typeof(audit.runtime_manifest #> '{provenance,activeProfiles}') = 'array'
          AND NOT jsonb_exists_any(audit.runtime_manifest #> '{provenance,activeProfiles}', ARRAY['test', 'local'])
    ), case_ids AS (
        SELECT value #>> '{}' AS id FROM verified,
             jsonb_path_query(adjudication, '$.caseEvidenceIds[*] ? (@.type() == "string")') value
    ), mechanism_ids AS (
        SELECT value #>> '{}' AS id FROM verified, jsonb_path_query(adjudication,
             '$.mechanismSteps[*] ? (@.supportBasis == "CASE_EVIDENCE").evidenceIds[*] ? (@.type() == "string")') value
    ), supporting AS (
        SELECT id FROM case_ids
        UNION SELECT id FROM mechanism_ids
        UNION SELECT value #>> '{}' FROM verified,
            jsonb_path_query(adjudication, '$.directionEvidenceIds[*] ? (@.type() == "string")') value
        UNION SELECT value #>> '{}' FROM verified,
            jsonb_path_query(adjudication, '$.temporalEvidenceIds[*] ? (@.type() == "string")') value
    ), exact_proofs AS (
        SELECT DISTINCT proof.evidence_id, proof.mention_id, proof.article_id, proof.event_id
        FROM verified
        JOIN relation_evidence_refs proof USING (hypothesis_id, analysis_id, verification_policy_version)
        JOIN supporting ON supporting.id = proof.evidence_id
        WHERE proof.resolution_status = 'RESOLVED_EXACT' AND proof.mention_id IS NOT NULL AND proof.article_id IS NOT NULL
    )
    SELECT decision.decision_id, decision.decision_version, proof.evidence_id,
           proof.mention_id, proof.article_id, proof.event_id
    FROM verified decision CROSS JOIN exact_proofs proof
    WHERE EXISTS (SELECT 1 FROM case_ids) AND EXISTS (SELECT 1 FROM mechanism_ids)
      AND (SELECT count(*) FROM supporting) BETWEEN 1 AND 64
      AND (SELECT count(*) FROM supporting) = (SELECT count(DISTINCT evidence_id) FROM exact_proofs)
      AND (SELECT count(*) FROM exact_proofs) = (SELECT count(DISTINCT evidence_id) FROM exact_proofs);
$$;

CREATE VIEW public_causal_chain_live_legs AS
SELECT leg.path_id, leg.path_version, leg.position, relation.relation_id, relation.relation_version
FROM public_causal_chain_legs leg
JOIN causal_decisions decision
  ON decision.decision_id = leg.decision_id AND decision.decision_version = leg.decision_version
JOIN relation_hypotheses hypothesis
  ON hypothesis.hypothesis_id = decision.hypothesis_id AND hypothesis.latest_decision_id = decision.decision_id
JOIN relation_publication_state_current publication
  ON publication.hypothesis_id = hypothesis.hypothesis_id AND publication.decision_id = decision.decision_id
JOIN event_relations relation
  ON relation.hypothesis_id = hypothesis.hypothesis_id AND relation.decision_id = decision.decision_id
 AND relation.relation_version = publication.relation_version
WHERE publication.state = 'ACTIVE' AND relation.status = 'ACTIVE'
  AND decision.outcome = 'ACCEPT' AND decision.evidence_level = 'SUPPORTED'
  AND publication.material_generation = decision.target_generation
  AND decision.target_generation >= hypothesis.latest_material_generation
  AND relation.source_event_id = leg.source_event_id AND relation.target_event_id = leg.target_event_id;

-- The version is a candidate until all exact decisions are active. Record the first activation
-- once per stable path ID, and keep that ordering key when a new path version replaces it.
CREATE FUNCTION activate_public_causal_chain(candidate_path UUID, candidate_version BIGINT, activated_at TIMESTAMPTZ)
RETURNS VOID LANGUAGE plpgsql AS $$
DECLARE first_at TIMESTAMPTZ;
BEGIN
    PERFORM pg_advisory_xact_lock(hashtextextended('public-causal-chain:' || candidate_path::text, 0));
    IF NOT EXISTS (
        SELECT 1
        FROM public_causal_chain_versions candidate
        JOIN mediated_causal_paths path
          ON path.path_id = candidate.path_id AND path.path_version = candidate.path_version
        WHERE candidate.path_id = candidate_path AND candidate.path_version = candidate_version
          AND candidate.first_published_at IS NULL AND path.status = 'ACTIVE'
          AND candidate.step_count = (
              SELECT count(*) FROM public_causal_chain_live_legs leg
              WHERE leg.path_id = candidate.path_id AND leg.path_version = candidate.path_version
          )
    ) THEN
        RETURN;
    END IF;
    INSERT INTO public_causal_chain_first_publication(path_id, first_published_at)
    VALUES (candidate_path, activated_at)
    ON CONFLICT (path_id) DO NOTHING;
    SELECT first_published_at INTO STRICT first_at
    FROM public_causal_chain_first_publication WHERE path_id = candidate_path;
    UPDATE public_causal_chain_versions SET first_published_at = first_at
    WHERE path_id = candidate_path AND path_version = candidate_version AND first_published_at IS NULL;
    UPDATE public_causal_chain_members SET first_published_at = first_at
    WHERE path_id = candidate_path AND path_version = candidate_version AND first_published_at IS NULL;
END;
$$;

CREATE FUNCTION activate_public_causal_chains_after_leg_publication() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE candidate RECORD;
BEGIN
    FOR candidate IN
        SELECT leg.path_id, leg.path_version
        FROM public_causal_chain_legs leg
        JOIN public_causal_chain_versions version USING (path_id, path_version)
        WHERE leg.decision_id = NEW.decision_id AND version.first_published_at IS NULL
        ORDER BY leg.path_id, leg.path_version
    LOOP
        PERFORM activate_public_causal_chain(candidate.path_id, candidate.path_version, NEW.updated_at);
    END LOOP;
    RETURN NEW;
END;
$$;

CREATE TRIGGER public_causal_chains_after_leg_publication
    AFTER INSERT OR UPDATE OF state, decision_id, relation_version ON relation_publication_state_current
    FOR EACH ROW WHEN (NEW.state = 'ACTIVE')
    EXECUTE FUNCTION activate_public_causal_chains_after_leg_publication();

-- Reconstruct only paths identified by an unambiguous durable workflow completion.
-- Legacy generic paths, alternative candidates and evidence placeholders do not authorize a backfill.
WITH completed_jobs AS (
    SELECT job.*,
           count(*) OVER (PARTITION BY job.completed_path_id, job.path_version) AS matches
    FROM causal_path_jobs job
    WHERE job.status = 'COMPLETED' AND job.completed_path_id IS NOT NULL
), workflow_paths AS MATERIALIZED (
    SELECT path.path_id, path.path_version, path.source_event_id, path.target_event_id, history.snapshot,
           job.job_id, alternative.alternative_index, alternative.event_ids,
           cardinality(alternative.event_ids) - 1 AS step_count
    FROM mediated_causal_paths path
    JOIN mediated_causal_path_versions history USING (path_id, path_version)
    JOIN completed_jobs job ON job.completed_path_id = path.path_id AND job.path_version = path.path_version
      AND job.source_event_id = path.source_event_id AND job.target_event_id = path.target_event_id
    JOIN causal_path_alternatives alternative
      ON alternative.job_id = job.job_id AND alternative.material_fingerprint = job.completed_path_material_fingerprint
    WHERE path.status = 'ACTIVE' AND path.mediation = 'MEDIATED' AND job.matches = 1
      AND cardinality(alternative.event_ids) BETWEEN 3 AND 5
      AND alternative.event_ids[1] = path.source_event_id
      AND alternative.event_ids[cardinality(alternative.event_ids)] = path.target_event_id
      AND (SELECT count(DISTINCT event_id) FROM unnest(alternative.event_ids) AS members(event_id)) =
          cardinality(alternative.event_ids)
      AND jsonb_typeof(history.snapshot -> 'steps') = 'array'
      AND jsonb_array_length(history.snapshot -> 'steps') = cardinality(alternative.event_ids) - 1
), verified_proofs AS MATERIALIZED (
    SELECT path.path_id, path.path_version, link.position,
           leg.cause_event_id, leg.effect_event_id, proof.*
    FROM workflow_paths path
    JOIN causal_path_alternative_legs link ON link.job_id = path.job_id
      AND link.alternative_index = path.alternative_index
    JOIN causal_path_leg_work leg ON leg.material_fingerprint = link.leg_material_fingerprint
    CROSS JOIN LATERAL public_causal_chain_review_proofs(
        leg.review_id, leg.candidate_id, leg.cause_event_id, leg.effect_event_id
    ) proof
    WHERE leg.status = 'ACCEPTED' AND leg.evidence_level = 'SUPPORTED'
      AND leg.cause_event_id = path.event_ids[link.position]
      AND leg.effect_event_id = path.event_ids[link.position + 1]
      AND (path.snapshot -> 'steps' -> (link.position - 1)) ->> 'causeRef' =
          CASE WHEN link.position = 1 THEN 'SOURCE' ELSE 'EVENT:' || leg.cause_event_id::text END
      AND (path.snapshot -> 'steps' -> (link.position - 1)) ->> 'effectRef' =
          CASE WHEN link.position = path.step_count THEN 'TARGET' ELSE 'EVENT:' || leg.effect_event_id::text END
      AND jsonb_exists((path.snapshot -> 'steps' -> (link.position - 1)) -> 'evidenceIds',
                      'review:' || leg.review_id::text)
), fully_verified AS MATERIALIZED (
    SELECT path_id, path_version
    FROM workflow_paths path
    WHERE path.step_count = (
        SELECT count(DISTINCT position)
        FROM verified_proofs proof
        WHERE proof.path_id = path.path_id AND proof.path_version = path.path_version
    )
), versions AS (
    INSERT INTO public_causal_chain_versions
        (path_id, path_version, source_event_id, target_event_id, step_count)
    SELECT path.path_id, path.path_version, path.source_event_id, path.target_event_id, path.step_count
    FROM workflow_paths path JOIN fully_verified USING (path_id, path_version)
    RETURNING path_id, path_version
), members AS (
    INSERT INTO public_causal_chain_members (path_id, path_version, event_id, position, role)
    SELECT path.path_id, path.path_version, member.event_id, member.ordinality - 1,
           CASE WHEN member.ordinality = 1 THEN 'SOURCE'
                WHEN member.ordinality = path.step_count + 1 THEN 'TARGET'
                ELSE 'INTERMEDIATE' END
    FROM workflow_paths path JOIN versions USING (path_id, path_version)
    CROSS JOIN LATERAL unnest(path.event_ids) WITH ORDINALITY member(event_id, ordinality)
), legs AS (
    INSERT INTO public_causal_chain_legs
        (path_id, path_version, position, source_event_id, target_event_id, decision_id, decision_version)
    SELECT DISTINCT proof.path_id, proof.path_version, proof.position, proof.cause_event_id,
                    proof.effect_event_id, proof.decision_id, proof.decision_version
    FROM verified_proofs proof JOIN versions USING (path_id, path_version)
    RETURNING path_id, path_version, position
)
INSERT INTO public_causal_chain_evidence (path_id, path_version, position, evidence_id, mention_id, article_id, event_id)
SELECT proof.path_id, proof.path_version, proof.position, proof.evidence_id, proof.mention_id, proof.article_id,
       proof.event_id
FROM verified_proofs proof JOIN legs USING (path_id, path_version, position);

INSERT INTO public_causal_chain_first_publication(path_id, first_published_at)
SELECT candidate.path_id, statement_timestamp()
FROM public_causal_chain_versions candidate
WHERE candidate.step_count = (
    SELECT count(*)
    FROM public_causal_chain_live_legs leg
    WHERE leg.path_id = candidate.path_id AND leg.path_version = candidate.path_version
);

UPDATE public_causal_chain_versions version SET first_published_at = first.first_published_at
FROM public_causal_chain_first_publication first
WHERE first.path_id = version.path_id;

UPDATE public_causal_chain_members member SET first_published_at = version.first_published_at
FROM public_causal_chain_versions version
WHERE version.path_id = member.path_id AND version.path_version = member.path_version
  AND version.first_published_at IS NOT NULL;
