package dev.vlfors.chainnews.validation.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.runtimemanifest.EffectiveRuntimeManifestReader;
import dev.vlfors.chainnews.validation.internal.application.ValidationContractException;
import dev.vlfors.chainnews.validation.internal.application.port.ActiveLlmRelationQuery;
import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.domain.EvidenceLevel;
import dev.vlfors.chainnews.validation.internal.domain.CandidateDiscovery;
import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.DecisionSupportProfile;
import dev.vlfors.chainnews.validation.internal.domain.EventRelation;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisIdentity;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisReconciliation;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisStatus;
import dev.vlfors.chainnews.validation.internal.domain.PendingBinding;
import dev.vlfors.chainnews.validation.internal.domain.ReasonCode;
import dev.vlfors.chainnews.validation.internal.domain.RelationFamily;
import dev.vlfors.chainnews.validation.internal.domain.RelationHypothesis;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;
import dev.vlfors.chainnews.validation.internal.domain.RelationStatus;
import dev.vlfors.chainnews.validation.internal.domain.RelationType;
import dev.vlfors.chainnews.validation.internal.domain.RevisionReason;
import dev.vlfors.chainnews.validation.internal.domain.SemanticState;
import dev.vlfors.chainnews.validation.internal.domain.VerificationReport;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * PostgreSQL decision state. It persists and reads; it never interprets causal semantics.
 * Callers own the transaction, so inbox, decision, relation state and outbox commit together.
 */
@Repository
class JdbcCausalDecisionStore implements CausalDecisionStore, ActiveLlmRelationQuery {
    private static final TypeReference<List<ReasonCode>> REASONS = new TypeReference<>() {};
    private static final String DECISION_COLUMNS = """
            d.decision_id, d.decision_version, d.hypothesis_id, d.analysis_id, d.candidate_id, d.target_generation,
            d.outcome, d.recommended_relation_type, d.accepted_relation_type, d.authority, d.reason_codes::text AS reasons,
            d.support_profile::text AS profile, d.verification_policy_version, d.scoring_policy_version,
            d.decision_policy_version, d.input_fingerprint, d.decided_at,
            coalesce(d.review_id, d.open_review_id) AS review_id, r.report::text AS report
            """;

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final EffectiveRuntimeManifestReader manifests;

    JdbcCausalDecisionStore(JdbcClient jdbc, ObjectMapper objectMapper, EffectiveRuntimeManifestReader manifests) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.manifests = manifests;
    }

    @Override
    public boolean acceptMessage(UUID messageId, String messageType, Instant now) {
        return jdbc.sql("""
                INSERT INTO causal_validation_inbox (message_id, message_type, received_at)
                VALUES (:messageId, :type, :now) ON CONFLICT (message_id) DO NOTHING
                """)
                        .param("messageId", messageId)
                        .param("type", messageType)
                        .param("now", utc(now))
                        .update()
                > 0;
    }

    @Override
    public void recordInboxOutcome(UUID messageId, String outcome) {
        jdbc.sql("UPDATE causal_validation_inbox SET outcome = :outcome WHERE message_id = :messageId")
                .param("outcome", outcome)
                .param("messageId", messageId)
                .update();
    }

    @Override
    public OpenHypothesisAdvance advanceOpenHypothesis(
            UUID openHypothesisId, long hypothesisVersion, UUID analysisId, OpenHypothesisState state, Instant now) {
        if (hypothesisVersion <= 0) throw new IllegalArgumentException("hypothesisVersion must be positive");
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('validation-open:' || :id, 0))")
                .param("id", openHypothesisId.toString())
                .query((row, number) -> Boolean.TRUE)
                .single();
        var current = jdbc.sql("""
                SELECT hypothesis_version,current_analysis_id,state
                FROM validation_open_hypothesis_versions WHERE open_hypothesis_id=:id
                """)
                .param("id", openHypothesisId)
                .query((row, number) -> new OpenVersion(
                        row.getLong("hypothesis_version"),
                        row.getObject("current_analysis_id", UUID.class),
                        OpenHypothesisState.valueOf(row.getString("state"))))
                .optional();
        var priorAnalysis = current.map(OpenVersion::analysisId).orElse(null);
        var accepted = current.isEmpty()
                || hypothesisVersion > current.orElseThrow().version()
                || hypothesisVersion == current.orElseThrow().version()
                        && current.orElseThrow().state() == OpenHypothesisState.DECISION
                        && state == OpenHypothesisState.INVALIDATED;
        if (!accepted) return new OpenHypothesisAdvance(false, priorAnalysis);
        var retainedAnalysis = state == OpenHypothesisState.DECISION ? analysisId : priorAnalysis;
        jdbc.sql("""
                INSERT INTO validation_open_hypothesis_versions(
                    open_hypothesis_id,hypothesis_version,current_analysis_id,state,updated_at)
                VALUES (:id,:version,:analysis,:state,:at)
                ON CONFLICT (open_hypothesis_id) DO UPDATE SET
                    hypothesis_version=EXCLUDED.hypothesis_version,
                    current_analysis_id=EXCLUDED.current_analysis_id,state=EXCLUDED.state,updated_at=EXCLUDED.updated_at
                """)
                .param("id", openHypothesisId)
                .param("version", hypothesisVersion)
                .param("analysis", retainedAnalysis, Types.OTHER)
                .param("state", state.name())
                .param("at", utc(now))
                .update();
        return new OpenHypothesisAdvance(true, priorAnalysis);
    }

    @Override
    public Registration registerDiscovery(HypothesisIdentity identity, CandidateDiscovery discovery, Instant now) {
        var hypothesis = ensureHypothesis(identity, now);
        var fingerprint = discovery.fingerprint(hypothesis.hypothesisId());
        var inserted = jdbc.sql("""
                INSERT INTO relation_hypothesis_discoveries (
                    hypothesis_id, candidate_id, candidate_lifecycle_version, evaluation_fingerprint, run_id,
                    target_generation, discovery_fingerprint, origin, material_fingerprint, discovered_at
                ) VALUES (:hypothesisId, :candidateId, :lifecycle, :evaluation, :runId, :generation, :fingerprint,
                    :origin, :material, :now)
                ON CONFLICT (candidate_id, candidate_lifecycle_version, evaluation_fingerprint, run_id, target_generation)
                DO NOTHING
                """)
                        .param("hypothesisId", hypothesis.hypothesisId())
                        .param("candidateId", discovery.candidateId())
                        .param("lifecycle", discovery.candidateLifecycleVersion())
                        .param("evaluation", discovery.evaluationFingerprint())
                        .param("runId", discovery.runId())
                        .param("generation", discovery.targetGeneration())
                        .param("fingerprint", fingerprint)
                        .param("origin", discovery.origin())
                        .param("material", discovery.materialFingerprint())
                        .param("now", utc(now))
                        .update()
                > 0;
        if (!inserted) {
            var stored = jdbc.sql("""
                    SELECT hypothesis_id FROM relation_hypothesis_discoveries
                    WHERE candidate_id = :candidateId AND candidate_lifecycle_version = :lifecycle
                      AND evaluation_fingerprint = :evaluation AND run_id = :runId AND target_generation = :generation
                    """)
                    .param("candidateId", discovery.candidateId())
                    .param("lifecycle", discovery.candidateLifecycleVersion())
                    .param("evaluation", discovery.evaluationFingerprint())
                    .param("runId", discovery.runId())
                    .param("generation", discovery.targetGeneration())
                    .query(UUID.class)
                    .single();
            if (!stored.equals(hypothesis.hypothesisId())) {
                throw new ValidationContractException("candidate discovery belongs to another hypothesis");
            }
        }
        if (inserted) {
            discovery
                    .channels()
                    .forEach(channel -> jdbc.sql("""
                    INSERT INTO relation_hypothesis_discovery_channels (
                        discovery_fingerprint, channel, channel_version, channel_rank, score_components,
                        quota_decision, reason_codes, material_fingerprint, created_at
                    ) VALUES (:discovery, :channel, :version, :rank, CAST(:scores AS JSONB),
                        :quota, CAST(:reasons AS JSONB), :material, :now)
                    """)
                            .param("discovery", fingerprint)
                            .param("channel", channel.channel())
                            .param("version", channel.channelVersion())
                            .param("rank", channel.rank())
                            .param("scores", objectMapper.writeValueAsString(channel.scoreComponents()))
                            .param("quota", channel.quotaDecision())
                            .param("reasons", objectMapper.writeValueAsString(channel.reasonCodes()))
                            .param("material", channel.materialFingerprint())
                            .param("now", utc(now))
                            .update());
        }
        var materialChanged = inserted
                && jdbc.sql("""
                UPDATE relation_hypotheses
                SET latest_material_generation = :generation, latest_material_fingerprint = :material,
                    updated_at = :now
                WHERE hypothesis_id = :hypothesisId
                  AND :generation >= latest_material_generation
                  AND latest_material_fingerprint IS DISTINCT FROM :material
                """)
                                .param("generation", discovery.targetGeneration())
                                .param("material", discovery.materialFingerprint())
                                .param("now", utc(now))
                                .param("hypothesisId", hypothesis.hypothesisId())
                                .update()
                        == 1;
        return new Registration(hypothesis.hypothesisId(), hypothesis.hypothesisCreated(), inserted, materialChanged);
    }

    @Override
    public Registration ensureHypothesis(HypothesisIdentity identity, Instant now) {
        // The id is a deterministic function of the identity, so a primary-key and an identity-key
        // conflict denote the same row; a concurrent insert may surface either one first.
        var created = jdbc.sql("""
                INSERT INTO relation_hypotheses (
                    hypothesis_id, source_event_id, target_event_id, relation_family, status, revision, created_at, updated_at
                ) VALUES (:hypothesisId, :sourceId, :targetId, :family, 'ACTIVE', 1, :now, :now)
                ON CONFLICT DO NOTHING
                """)
                        .param("hypothesisId", identity.hypothesisId())
                        .param("sourceId", identity.sourceEventId())
                        .param("targetId", identity.targetEventId())
                        .param("family", identity.relationFamily().name())
                        .param("now", utc(now))
                        .update()
                > 0;
        return new Registration(identity.hypothesisId(), created, false, false);
    }

    @Override
    public Optional<RelationHypothesis> findHypothesis(UUID hypothesisId) {
        return hypothesis(hypothesisId, "");
    }

    @Override
    public Optional<RelationHypothesis> lockHypothesis(UUID hypothesisId) {
        return hypothesis(hypothesisId, " FOR UPDATE");
    }

    private Optional<RelationHypothesis> hypothesis(UUID hypothesisId, String lock) {
        return jdbc.sql("""
                SELECT hypothesis_id, source_event_id, target_event_id, relation_family, status, revision,
                    latest_decision_id, latest_decision_version, latest_target_generation,
                    latest_material_generation, created_at, updated_at
                FROM relation_hypotheses WHERE hypothesis_id = :hypothesisId
                """ + lock)
                .param("hypothesisId", hypothesisId)
                .query((row, n) -> new RelationHypothesis(
                        row.getObject("hypothesis_id", UUID.class),
                        new HypothesisIdentity(
                                row.getObject("source_event_id", UUID.class),
                                row.getObject("target_event_id", UUID.class),
                                RelationFamily.valueOf(row.getString("relation_family"))),
                        HypothesisStatus.valueOf(row.getString("status")),
                        row.getLong("revision"),
                        row.getObject("latest_decision_id", UUID.class),
                        row.getLong("latest_decision_version"),
                        row.getLong("latest_target_generation"),
                        row.getLong("latest_material_generation"),
                        instant(row, "created_at"),
                        instant(row, "updated_at")))
                .optional();
    }

    @Override
    public RelationLifecycle.Transition revokeForMaterialChange(UUID hypothesisId, Instant now) {
        var transition = RelationLifecycle.revokeWithoutDecision(currentRelation(hypothesisId), now);
        if (transition.version() != null) {
            appendRelationVersion(transition.version(), "MATERIAL_CHANGED", now);
            recordPublicationState(
                    hypothesisId,
                    "REVOKED",
                    transition.version().decisionId(),
                    transition.version().relationVersion(),
                    transition.version().targetGeneration(),
                    "MATERIAL_CHANGED",
                    now);
        }
        return transition;
    }

    @Override
    public Optional<CausalDecision> findDecision(
            UUID analysisId,
            String verificationPolicyVersion,
            String scoringPolicyVersion,
            String decisionPolicyVersion) {
        return jdbc.sql("SELECT " + DECISION_COLUMNS + """
                FROM causal_decisions d JOIN causal_verification_reports r ON r.decision_id = d.decision_id
                WHERE d.analysis_id = :analysisId AND d.verification_policy_version = :verification
                  AND d.scoring_policy_version = :scoring AND d.decision_policy_version = :decision
                """)
                .param("analysisId", analysisId)
                .param("verification", verificationPolicyVersion)
                .param("scoring", scoringPolicyVersion)
                .param("decision", decisionPolicyVersion)
                .query((row, n) -> decision(row))
                .optional();
    }

    @Override
    public void recordRevision(
            UUID hypothesisId,
            UUID priorDecisionId,
            UUID analysisId,
            boolean revised,
            List<RevisionReason> reasons,
            Instant recordedAt) {
        jdbc.sql("""
                INSERT INTO causal_decision_revisions (analysis_id, hypothesis_id, prior_decision_id, outcome, reasons,
                    recorded_at)
                VALUES (:analysisId, :hypothesisId, :prior, :outcome, CAST(:reasons AS JSONB), :at)
                ON CONFLICT (analysis_id) DO NOTHING
                """)
                .param("analysisId", analysisId)
                .param("hypothesisId", hypothesisId)
                .param("prior", priorDecisionId)
                .param("outcome", revised ? "REVISED" : "KEPT")
                .param(
                        "reasons",
                        objectMapper.writeValueAsString(
                                reasons.stream().map(Enum::name).toList()))
                .param("at", utc(recordedAt))
                .update();
    }

    @Override
    public Optional<CausalDecision> latestModelReject(UUID hypothesisId) {
        return jdbc.sql("SELECT " + DECISION_COLUMNS + """
                FROM causal_decisions d JOIN causal_verification_reports r ON r.decision_id = d.decision_id
                WHERE d.hypothesis_id = :hypothesisId AND d.authority = 'LLM' AND d.outcome = 'REJECT'
                ORDER BY d.decision_version DESC LIMIT 1
                """)
                .param("hypothesisId", hypothesisId)
                .query((row, n) -> decision(row))
                .optional();
    }

    @Override
    public Optional<CausalDecision> findDecision(UUID decisionId) {
        return jdbc.sql("SELECT " + DECISION_COLUMNS + """
                FROM causal_decisions d JOIN causal_verification_reports r ON r.decision_id = d.decision_id
                WHERE d.decision_id = :decisionId
                """)
                .param("decisionId", decisionId)
                .query((row, n) -> decision(row))
                .optional();
    }

    @Override
    public List<UUID> currentShadowAcceptDecisionIds(int limit) {
        return jdbc.sql("""
                SELECT d.decision_id
                FROM relation_publication_state_current publication
                JOIN causal_decisions d ON d.decision_id = publication.decision_id
                WHERE publication.state = 'SHADOW'
                  AND d.outcome = 'ACCEPT'
                  AND d.decision_policy_version = 'open-proposition-publication-v1'
                ORDER BY d.decided_at, d.decision_id
                LIMIT :limit
                """).param("limit", limit).query(UUID.class).list();
    }

    @Override
    public boolean analysisDecided(UUID hypothesisId, UUID analysisId) {
        return jdbc.sql("""
                SELECT 1 FROM causal_decisions WHERE hypothesis_id = :hypothesisId AND analysis_id = :analysisId LIMIT 1
                """)
                .param("hypothesisId", hypothesisId)
                .param("analysisId", analysisId)
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    @Override
    public Optional<EventRelation> findRelation(UUID relationId) {
        return jdbc.sql("SELECT * FROM event_relations WHERE relation_id = :relationId")
                .param("relationId", relationId)
                .query((row, n) -> relation(row))
                .optional();
    }

    @Override
    public Optional<EventRelation> currentRelation(UUID hypothesisId) {
        return jdbc.sql("SELECT * FROM event_relations WHERE hypothesis_id = :hypothesisId")
                .param("hypothesisId", hypothesisId)
                .query((row, n) -> relation(row))
                .optional();
    }

    @Override
    public boolean revokedForMaterialChange(UUID relationId, long relationVersion) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM event_relation_versions
                    WHERE relation_id=:relationId AND relation_version=:version
                      AND status='REVOKED' AND change_cause='MATERIAL_CHANGED')
                """)
                .param("relationId", relationId)
                .param("version", relationVersion)
                .query(Boolean.class)
                .single();
    }

    @Override
    public boolean activationWouldCreateCycle(UUID sourceEventId, UUID targetEventId) {
        if (sourceEventId.equals(targetEventId)) return true;
        // One transaction-wide lock serializes topology additions across every application instance. Without it,
        // concurrent A -> B and B -> A transactions could both inspect the old acyclic snapshot and then commit.
        jdbc.sql("""
                SELECT 1
                FROM (SELECT pg_advisory_xact_lock(
                    hashtextextended('chainnews:causal-graph-activation', 0))) AS graph_lock
                """).query(Integer.class).single();
        var alreadyActive = jdbc.sql("""
                SELECT EXISTS (
                    SELECT 1 FROM event_relations
                    WHERE status = 'ACTIVE' AND source_event_id = :source AND target_event_id = :target
                )
                """)
                .param("source", sourceEventId)
                .param("target", targetEventId)
                .query(Boolean.class)
                .single();
        if (alreadyActive) return false;
        return jdbc.sql("""
                WITH RECURSIVE reachable(event_id) AS (
                    SELECT target_event_id
                    FROM event_relations
                    WHERE status = 'ACTIVE' AND source_event_id = :target
                    UNION
                    SELECT relation.target_event_id
                    FROM event_relations relation
                    JOIN reachable path ON relation.source_event_id = path.event_id
                    WHERE relation.status = 'ACTIVE'
                )
                SELECT EXISTS (SELECT 1 FROM reachable WHERE event_id = :source)
                """)
                .param("source", sourceEventId)
                .param("target", targetEventId)
                .query(Boolean.class)
                .single();
    }

    @Override
    public boolean attachAnalysis(UUID hypothesisId, CandidateDiscovery discovery, UUID analysisId) {
        var attached = jdbc.sql("""
                UPDATE relation_hypothesis_discoveries SET analysis_id = :analysisId
                WHERE hypothesis_id = :hypothesisId AND candidate_id = :candidateId
                  AND candidate_lifecycle_version = :lifecycle AND evaluation_fingerprint = :evaluation
                  AND run_id = :runId AND target_generation = :generation AND analysis_id IS NULL
                """)
                .param("analysisId", analysisId)
                .param("hypothesisId", hypothesisId)
                .param("candidateId", discovery.candidateId())
                .param("lifecycle", discovery.candidateLifecycleVersion())
                .param("evaluation", discovery.evaluationFingerprint())
                .param("runId", discovery.runId())
                .param("generation", discovery.targetGeneration())
                .update();
        if (attached == 1) return true;
        return jdbc.sql("""
                SELECT analysis_id FROM relation_hypothesis_discoveries
                WHERE hypothesis_id = :hypothesisId AND candidate_id = :candidateId
                  AND candidate_lifecycle_version = :lifecycle AND evaluation_fingerprint = :evaluation
                  AND run_id = :runId AND target_generation = :generation
                """)
                .param("hypothesisId", hypothesisId)
                .param("candidateId", discovery.candidateId())
                .param("lifecycle", discovery.candidateLifecycleVersion())
                .param("evaluation", discovery.evaluationFingerprint())
                .param("runId", discovery.runId())
                .param("generation", discovery.targetGeneration())
                .query(UUID.class)
                .optional()
                .filter(analysisId::equals)
                .isPresent();
    }

    @Override
    public void commitDecision(CausalDecision decision, RelationLifecycle.Transition transition, Instant now) {
        commitDecision(decision, transition, now, null);
    }

    @Override
    public void materializeAcceptedRelation(
            CausalDecision decision, RelationLifecycle.Transition transition, Instant now) {
        var relation = transition.version();
        if (transition.change() != RelationLifecycle.Change.ACCEPTED
                || relation == null
                || decision.outcome() != DecisionOutcome.ACCEPT
                || !decision.decisionId().equals(relation.decisionId())) {
            throw new IllegalArgumentException("an existing ACCEPT decision and its accepted relation are required");
        }
        appendRelationVersion(relation, "SHADOW_PROMOTION", now);
        recordPublicationState(
                decision.hypothesisId(),
                "ACTIVE",
                decision.decisionId(),
                relation.relationVersion(),
                decision.targetGeneration(),
                "SHADOW_PROMOTED",
                now);
    }

    @Override
    public void commitDecision(
            CausalDecision decision, RelationLifecycle.Transition transition, Instant now, String statedEvidenceLevel) {
        var runtime = manifests.current();
        jdbc.sql("""
                INSERT INTO causal_decisions (
                    decision_id, hypothesis_id, decision_version, analysis_id, candidate_id, target_generation, outcome,
                    recommended_relation_type, accepted_relation_type, authority, reason_codes, support_profile,
                    support_score, verification_policy_version, scoring_policy_version, decision_policy_version,
                    input_fingerprint, decided_at, review_id, open_review_id, evidence_level,
                    runtime_manifest, runtime_manifest_fingerprint
                ) VALUES (:decisionId, :hypothesisId, :version, :analysisId, :candidateId, :generation, :outcome,
                    :recommended, :accepted, :authority, CAST(:reasons AS JSONB), CAST(:profile AS JSONB), :score,
                    :verification, :scoring, :decision, :input, :decidedAt, :reviewId, :openReviewId, :evidenceLevel,
                    CAST(:runtimeManifest AS JSONB), :runtimeFingerprint)
                """)
                .param("decisionId", decision.decisionId())
                .param("hypothesisId", decision.hypothesisId())
                .param("version", decision.decisionVersion())
                .param("analysisId", decision.analysisId())
                .param("candidateId", decision.candidateId())
                .param("generation", decision.targetGeneration())
                .param("outcome", decision.outcome().name())
                .param("recommended", name(decision.recommendedRelationType()))
                .param("accepted", name(decision.acceptedRelationType()))
                .param("authority", decision.authority().name())
                .param("reasons", objectMapper.writeValueAsString(decision.reasonCodes()))
                .param("profile", objectMapper.writeValueAsString(decision.supportProfile()))
                .param("score", decision.supportProfile().supportScore())
                .param("verification", decision.verificationPolicyVersion())
                .param("scoring", decision.scoringPolicyVersion())
                .param("decision", decision.decisionPolicyVersion())
                .param("input", decision.inputFingerprint())
                .param("decidedAt", utc(decision.decidedAt()))
                .param("reviewId", openReview(decision) ? null : decision.reviewId(), Types.OTHER)
                .param("openReviewId", openReview(decision) ? decision.reviewId() : null, Types.OTHER)
                .param(
                        "evidenceLevel",
                        statedEvidenceLevel == null
                                ? EvidenceLevel.of(decision.verificationReport())
                                        .name()
                                : statedEvidenceLevel)
                .param("runtimeManifest", objectMapper.writeValueAsString(runtime.document()))
                .param("runtimeFingerprint", runtime.fingerprint())
                .update();
        var report = decision.verificationReport();
        jdbc.sql("""
                INSERT INTO causal_verification_reports (
                    decision_id, hypothesis_id, analysis_id, verification_policy_version, report, created_at
                ) VALUES (:decisionId, :hypothesisId, :analysisId, :version, CAST(:report AS JSONB), :now)
                """)
                .param("decisionId", decision.decisionId())
                .param("hypothesisId", report.hypothesisId())
                .param("analysisId", report.analysisId())
                .param("version", report.verificationPolicyVersion())
                .param("report", objectMapper.writeValueAsString(report))
                .param("now", utc(now))
                .update();
        report.evidenceRefs()
                .forEach(ref -> jdbc.sql("""
                INSERT INTO relation_evidence_refs (
                    analysis_id, verification_policy_version, evidence_id, evidence_role, position, target_kind,
                    target_ref, hypothesis_id, decision_id, event_id, article_id, mention_id, publisher_key,
                    provenance_fingerprint, assertion_mode, strength, resolution_status
                ) VALUES (:analysisId, :version, :evidenceId, :role, :position, :targetKind, :targetRef, :hypothesisId,
                    :decisionId, :eventId, :articleId, :mentionId, :publisher, :provenance, :mode, :strength, :status)
                ON CONFLICT DO NOTHING
                """)
                        .param("analysisId", ref.analysisId())
                        .param("version", report.verificationPolicyVersion())
                        .param("evidenceId", ref.evidenceId())
                        .param("role", ref.evidenceRole().name())
                        .param("position", ref.position().name())
                        .param("targetKind", ref.targetKind().name())
                        .param("targetRef", ref.targetRef())
                        .param("hypothesisId", ref.hypothesisId())
                        .param("decisionId", decision.decisionId())
                        .param("eventId", ref.eventId())
                        .param("articleId", ref.articleId())
                        .param("mentionId", ref.mentionId())
                        .param("publisher", ref.publisherKey())
                        .param("provenance", ref.provenanceFingerprint())
                        .param("mode", ref.assertionMode().name())
                        .param("strength", ref.strength().name())
                        .param("status", ref.resolutionStatus().name())
                        .update());
        var updated = jdbc.sql("""
                UPDATE relation_hypotheses SET status = :status, revision = revision + 1,
                    latest_decision_id = :decisionId, latest_decision_version = :version,
                    latest_target_generation = GREATEST(latest_target_generation, :generation), updated_at = :now
                WHERE hypothesis_id = :hypothesisId AND latest_decision_version = :version - 1
                """)
                .param("status", HypothesisStatus.of(decision.outcome()).name())
                .param("decisionId", decision.decisionId())
                .param("version", decision.decisionVersion())
                .param("generation", decision.targetGeneration())
                .param("now", utc(now))
                .param("hypothesisId", decision.hypothesisId())
                .update();
        if (updated != 1)
            throw new IllegalStateException("decision version was not assigned under the hypothesis lock");
        if (transition.version() != null) appendRelationVersion(transition.version(), "DECISION", now);
        jdbc.sql("""
                INSERT INTO causal_semantic_states (
                    decision_id, hypothesis_id, state, reason_codes, material_generation, recorded_at
                ) VALUES (:decisionId, :hypothesisId, :state, CAST(:reasons AS JSONB), :generation, :now)
                ON CONFLICT (decision_id) DO NOTHING
                """)
                .param("decisionId", decision.decisionId())
                .param("hypothesisId", decision.hypothesisId())
                .param("state", SemanticState.of(decision.outcome()).name())
                .param(
                        "reasons",
                        objectMapper.writeValueAsString(
                                decision.reasonCodes().stream().map(Enum::name).toList()))
                .param("generation", decision.targetGeneration())
                .param("now", utc(now))
                .update();
        var publication = transition.version() == null
                ? "SHADOW"
                : transition.version().status() == RelationStatus.ACTIVE ? "ACTIVE" : "REVOKED";
        recordPublicationState(
                decision.hypothesisId(),
                publication,
                decision.decisionId(),
                transition.version() == null ? null : transition.version().relationVersion(),
                decision.targetGeneration(),
                "DECISION_" + publication,
                now);
    }

    private void recordPublicationState(
            UUID hypothesisId,
            String state,
            UUID decisionId,
            Long relationVersion,
            long materialGeneration,
            String reason,
            Instant now) {
        jdbc.sql("""
                WITH next AS (
                    SELECT COALESCE(MAX(state_version), 0) + 1 AS version
                    FROM relation_publication_state_versions WHERE hypothesis_id = :hypothesisId
                ), inserted AS (
                    INSERT INTO relation_publication_state_versions (
                        hypothesis_id, state_version, state, decision_id, relation_version,
                        material_generation, reason_code, recorded_at
                    ) SELECT :hypothesisId, version, :state, :decisionId, :relationVersion,
                        :generation, :reason, :now FROM next
                    RETURNING state_version
                )
                INSERT INTO relation_publication_state_current (
                    hypothesis_id, state_version, state, decision_id, relation_version,
                    material_generation, updated_at
                ) SELECT :hypothesisId, state_version, :state, :decisionId, :relationVersion,
                    :generation, :now FROM inserted
                ON CONFLICT (hypothesis_id) DO UPDATE SET
                    state_version = EXCLUDED.state_version, state = EXCLUDED.state,
                    decision_id = EXCLUDED.decision_id, relation_version = EXCLUDED.relation_version,
                    material_generation = EXCLUDED.material_generation, updated_at = EXCLUDED.updated_at
                """)
                .param("hypothesisId", hypothesisId)
                .param("state", state)
                .param("decisionId", decisionId)
                .param("relationVersion", relationVersion)
                .param("generation", materialGeneration)
                .param("reason", reason)
                .param("now", utc(now))
                .update();
    }

    @Override
    public void appendRelationVersion(EventRelation version, String cause, Instant now) {
        if (version.status() == RelationStatus.ACTIVE) {
            if (activationWouldCreateCycle(version.sourceEventId(), version.targetEventId())) {
                throw new IllegalStateException("active causal relation would create a graph cycle");
            }
            var pending = jdbc.sql("""
                    SELECT origin FROM relation_hypothesis_discoveries WHERE hypothesis_id = :id
                    """).param("id", version.hypothesisId()).query(String.class).list().stream()
                    .allMatch(PendingBinding::blocksActivation);
            var any = jdbc.sql("SELECT count(*) FROM relation_hypothesis_discoveries WHERE hypothesis_id = :id")
                    .param("id", version.hypothesisId())
                    .query(Long.class)
                    .single();
            if (any > 0 && pending) {
                throw new IllegalStateException("unresolved proposition evidence cannot activate a relation");
            }
        }
        jdbc.sql("""
                INSERT INTO event_relation_versions (
                    relation_id, relation_version, hypothesis_id, source_event_id, target_event_id, relation_type, status,
                    decision_id, decision_version, analysis_id, target_generation, support_score, scoring_policy_version,
                    decision_policy_version, valid_from, valid_until, supersedes_version, change_cause, created_at
                ) VALUES (:relationId, :version, :hypothesisId, :sourceId, :targetId, :type, :status, :decisionId,
                    :decisionVersion, :analysisId, :generation, :score, :scoring, :decision, :validFrom, :validUntil,
                    :supersedes, :cause, :now)
                """)
                .param("relationId", version.relationId())
                .param("version", version.relationVersion())
                .param("hypothesisId", version.hypothesisId())
                .param("sourceId", version.sourceEventId())
                .param("targetId", version.targetEventId())
                .param("type", version.relationType().name())
                .param("status", version.status().name())
                .param("decisionId", version.decisionId())
                .param("decisionVersion", version.decisionVersion())
                .param("analysisId", version.analysisId())
                .param("generation", version.targetGeneration())
                .param("score", version.supportScore())
                .param("scoring", version.scoringPolicyVersion())
                .param("decision", version.decisionPolicyVersion())
                .param("validFrom", utc(version.validFrom()))
                .param("validUntil", utcOrNull(version.validUntil()))
                .param("supersedes", version.supersedesVersion())
                .param("cause", cause)
                .param("now", utc(now))
                .update();
        jdbc.sql("""
                INSERT INTO event_relations (
                    relation_id, hypothesis_id, source_event_id, target_event_id, relation_type, status, relation_version,
                    decision_id, decision_version, analysis_id, target_generation, support_score, scoring_policy_version,
                    decision_policy_version, valid_from, valid_until, supersedes_version, updated_at
                ) VALUES (:relationId, :hypothesisId, :sourceId, :targetId, :type, :status, :version, :decisionId,
                    :decisionVersion, :analysisId, :generation, :score, :scoring, :decision, :validFrom, :validUntil,
                    :supersedes, :now)
                ON CONFLICT (relation_id) DO UPDATE SET relation_type = EXCLUDED.relation_type, status = EXCLUDED.status,
                    relation_version = EXCLUDED.relation_version, decision_id = EXCLUDED.decision_id,
                    decision_version = EXCLUDED.decision_version, analysis_id = EXCLUDED.analysis_id,
                    target_generation = EXCLUDED.target_generation, support_score = EXCLUDED.support_score,
                    scoring_policy_version = EXCLUDED.scoring_policy_version,
                    decision_policy_version = EXCLUDED.decision_policy_version, valid_from = EXCLUDED.valid_from,
                    valid_until = EXCLUDED.valid_until, supersedes_version = EXCLUDED.supersedes_version,
                    updated_at = EXCLUDED.updated_at
                """)
                .param("relationId", version.relationId())
                .param("hypothesisId", version.hypothesisId())
                .param("sourceId", version.sourceEventId())
                .param("targetId", version.targetEventId())
                .param("type", version.relationType().name())
                .param("status", version.status().name())
                .param("version", version.relationVersion())
                .param("decisionId", version.decisionId())
                .param("decisionVersion", version.decisionVersion())
                .param("analysisId", version.analysisId())
                .param("generation", version.targetGeneration())
                .param("score", version.supportScore())
                .param("scoring", version.scoringPolicyVersion())
                .param("decision", version.decisionPolicyVersion())
                .param("validFrom", utc(version.validFrom()))
                .param("validUntil", utcOrNull(version.validUntil()))
                .param("supersedes", version.supersedesVersion())
                .param("now", utc(now))
                .update();
    }

    @Override
    public boolean recordReconciliation(HypothesisReconciliation reconciliation) {
        return jdbc.sql("""
                INSERT INTO relation_hypothesis_reconciliations (
                    reconciliation_id, old_hypothesis_id, new_hypothesis_id, reason, upstream_event_version, reconciled_at
                ) VALUES (:id, :oldId, :newId, :reason, :version, :at) ON CONFLICT DO NOTHING
                """)
                        .param("id", reconciliation.reconciliationId())
                        .param("oldId", reconciliation.oldHypothesisId())
                        .param("newId", reconciliation.newHypothesisId())
                        .param("reason", reconciliation.reason())
                        .param("version", reconciliation.upstreamEventVersion())
                        .param("at", utc(reconciliation.reconciledAt()))
                        .update()
                > 0;
    }

    @Override
    public boolean bootstrapCompleted() {
        return jdbc.sql("SELECT 1 FROM validation_bootstrap_state WHERE singleton")
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    @Override
    public void markBootstrapCompleted(Instant now) {
        jdbc.sql("""
                INSERT INTO validation_bootstrap_state (singleton, completed_at) VALUES (TRUE, :now)
                ON CONFLICT (singleton) DO NOTHING
                """).param("now", utc(now)).update();
    }

    private CausalDecision decision(ResultSet row) throws SQLException {
        return new CausalDecision(
                row.getObject("decision_id", UUID.class),
                row.getLong("decision_version"),
                row.getObject("hypothesis_id", UUID.class),
                row.getObject("analysis_id", UUID.class),
                row.getObject("candidate_id", UUID.class),
                row.getLong("target_generation"),
                DecisionOutcome.valueOf(row.getString("outcome")),
                type(row.getString("recommended_relation_type")),
                type(row.getString("accepted_relation_type")),
                CausalDecision.Authority.valueOf(row.getString("authority")),
                objectMapper.readValue(row.getString("report"), VerificationReport.class),
                objectMapper.readValue(row.getString("profile"), DecisionSupportProfile.class),
                objectMapper.readValue(row.getString("reasons"), REASONS),
                row.getString("verification_policy_version"),
                row.getString("scoring_policy_version"),
                row.getString("decision_policy_version"),
                row.getString("input_fingerprint").strip(),
                instant(row, "decided_at"),
                row.getObject("review_id", UUID.class));
    }

    static EventRelation relation(ResultSet row) throws SQLException {
        var until = row.getObject("valid_until", OffsetDateTime.class);
        var supersedes = row.getObject("supersedes_version", Long.class);
        return new EventRelation(
                row.getObject("relation_id", UUID.class),
                row.getObject("hypothesis_id", UUID.class),
                row.getObject("source_event_id", UUID.class),
                row.getObject("target_event_id", UUID.class),
                RelationType.valueOf(row.getString("relation_type")),
                RelationStatus.valueOf(row.getString("status")),
                row.getLong("relation_version"),
                row.getObject("decision_id", UUID.class),
                row.getLong("decision_version"),
                row.getObject("analysis_id", UUID.class),
                row.getLong("target_generation"),
                row.getDouble("support_score"),
                row.getString("scoring_policy_version"),
                row.getString("decision_policy_version"),
                instant(row, "valid_from"),
                until == null ? null : until.toInstant(),
                supersedes);
    }

    private static RelationType type(String value) {
        return value == null ? null : RelationType.valueOf(value);
    }

    private static String name(RelationType type) {
        return type == null ? null : type.name();
    }

    private static boolean openReview(CausalDecision decision) {
        return "open-proposition-publication-v1".equals(decision.decisionPolicyVersion());
    }

    private record OpenVersion(long version, UUID analysisId, OpenHypothesisState state) {}

    static Instant instant(ResultSet row, String column) throws SQLException {
        return row.getObject(column, OffsetDateTime.class).toInstant();
    }

    @Override
    public List<UUID> activeLlmRelationHypotheses(UUID reviewId, Instant decidedFrom, Instant decidedTo, int limit) {
        return jdbc.sql("""
                SELECT r.hypothesis_id FROM event_relations r
                JOIN causal_decisions d ON d.decision_id = r.decision_id
                WHERE r.status = 'ACTIVE' AND d.authority = 'LLM'
                  AND (CAST(:reviewId AS UUID) IS NULL
                       OR coalesce(d.review_id, d.open_review_id) = CAST(:reviewId AS UUID))
                  AND (CAST(:decidedFrom AS TIMESTAMPTZ) IS NULL OR d.decided_at >= CAST(:decidedFrom AS TIMESTAMPTZ))
                  AND (CAST(:decidedTo AS TIMESTAMPTZ) IS NULL OR d.decided_at < CAST(:decidedTo AS TIMESTAMPTZ))
                ORDER BY d.decided_at, r.hypothesis_id
                LIMIT :limit
                """)
                .param("reviewId", reviewId)
                .param("decidedFrom", utcOrNull(decidedFrom))
                .param("decidedTo", utcOrNull(decidedTo))
                .param("limit", limit)
                .query(UUID.class)
                .list();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static OffsetDateTime utcOrNull(Instant instant) {
        return instant == null ? null : utc(instant);
    }
}
