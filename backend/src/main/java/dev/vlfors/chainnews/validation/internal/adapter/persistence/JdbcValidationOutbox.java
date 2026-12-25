package dev.vlfors.chainnews.validation.internal.adapter.persistence;

import dev.vlfors.chainnews.validation.internal.application.port.RelationDecisionPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.RelationHypothesisBindingPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.MediatedCausalPathLifecyclePublisher;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;
import dev.vlfors.chainnews.validation.internal.domain.CandidateDiscovery;
import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.DecisionSupportProfile;
import dev.vlfors.chainnews.validation.internal.domain.EventRelation;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisIdentity;
import dev.vlfors.chainnews.validation.internal.domain.RelationHypothesis;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;
import dev.vlfors.chainnews.validation.internal.domain.RelationStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Shared transactional outbox of validation. Payloads are safe headers: IDs, versions, codes,
 * policy versions and the policy support score ({@code scoreKind=POLICY_SUPPORT_SCORE}); never
 * evidence statements, rationale or raw model output, and never a {@code confidence} field.
 * Publication is idempotent by {@code (aggregateType, aggregateId, eventType, aggregateVersion)}.
 */
@Repository
class JdbcValidationOutbox
        implements RelationHypothesisBindingPublisher, RelationDecisionPublisher, MediatedCausalPathLifecyclePublisher {
    static final String REGISTERED_TYPE = "relation-hypothesis.registered";
    static final String DECISION_TYPE = "causal-decision.completed";
    static final String REJECTED_TYPE = "relation.rejected";
    static final String MODEL_REVIEW_REQUESTED_TYPE = "causal-model-review.requested";

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    JdbcValidationOutbox(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    public void pathChanged(MediatedCausalPath path) {
        var messageId = UUID.randomUUID();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("messageId", messageId);
        payload.put("schemaVersion", 1);
        payload.put("pathId", path.pathId());
        payload.put("pathVersion", path.pathVersion());
        payload.put("sourceEventId", path.sourceEventId());
        payload.put("targetEventId", path.targetEventId());
        payload.put("mediation", path.mediation().name());
        payload.put("status", path.status().name());
        payload.put("materialFingerprint", path.materialFingerprint());
        insert(
                messageId,
                "MEDIATED_CAUSAL_PATH",
                path.pathId(),
                path.pathVersion(),
                "mediated-causal-path.changed",
                path.pathId().toString(),
                path.pathId(),
                null,
                payload,
                path.recordedAt());
    }

    @Override
    public void registered(
            UUID hypothesisId,
            HypothesisIdentity identity,
            CandidateDiscovery discovery,
            UUID correlationId,
            UUID causationId,
            Instant registeredAt) {
        var fingerprint = discovery.fingerprint(hypothesisId);
        var messageId = UUID.randomUUID();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("messageId", messageId);
        payload.put("schemaVersion", 1);
        payload.put("hypothesisId", hypothesisId);
        payload.put("candidateId", discovery.candidateId());
        payload.put("candidateLifecycleVersion", discovery.candidateLifecycleVersion());
        payload.put("evaluationFingerprint", discovery.evaluationFingerprint());
        payload.put("runId", discovery.runId());
        payload.put("targetGeneration", discovery.targetGeneration());
        payload.put("sourceEventId", identity.sourceEventId());
        payload.put("targetEventId", identity.targetEventId());
        payload.put("relationFamily", identity.relationFamily().name());
        payload.put("discoveryFingerprint", fingerprint);
        payload.put("correlationId", correlationId);
        payload.put("causationId", causationId);
        payload.put("registeredAt", registeredAt);
        insert(
                messageId,
                "RELATION_HYPOTHESIS_DISCOVERY",
                UUID.nameUUIDFromBytes(fingerprint.getBytes(StandardCharsets.UTF_8)),
                1,
                REGISTERED_TYPE,
                identity.targetEventId().toString(),
                correlationId == null ? hypothesisId : correlationId,
                causationId,
                payload,
                registeredAt);
    }

    @Override
    public void decisionCompleted(
            CausalDecision decision, RelationHypothesis hypothesis, EventRelation relation, UUID correlationId) {
        var messageId = UUID.randomUUID();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("messageId", messageId);
        payload.put("schemaVersion", 1);
        payload.put("decisionId", decision.decisionId());
        payload.put("decisionVersion", decision.decisionVersion());
        payload.put("hypothesisId", decision.hypothesisId());
        payload.put("candidateId", decision.candidateId());
        payload.put("analysisId", decision.analysisId());
        payload.put("sourceEventId", hypothesis.identity().sourceEventId());
        payload.put("targetEventId", hypothesis.identity().targetEventId());
        payload.put("origin", discoveryOrigin(decision.hypothesisId(), decision.candidateId()));
        payload.put("active", relation != null && relation.status() == RelationStatus.ACTIVE);
        payload.put("hypothesisVersion", hypothesis.revision() + 1);
        payload.put("analysisConclusion", decision.verificationReport().facts().assessmentConclusion());
        payload.put("outcome", decision.outcome().name());
        payload.put("authority", decision.authority().name());
        payload.put(
                "reasonCodes", decision.reasonCodes().stream().map(Enum::name).toList());
        payload.put("recommendedRelationType", name(decision.recommendedRelationType()));
        payload.put("acceptedRelationType", name(decision.acceptedRelationType()));
        payload.put("verificationPolicyVersion", decision.verificationPolicyVersion());
        payload.put("scoringPolicyVersion", decision.scoringPolicyVersion());
        payload.put("decisionPolicyVersion", decision.decisionPolicyVersion());
        payload.put("inputFingerprint", decision.inputFingerprint());
        payload.put("supportScore", decision.supportProfile().supportScore());
        payload.put("scoreKind", DecisionSupportProfile.SCORE_KIND);
        payload.put("relationId", relation == null ? null : relation.relationId());
        payload.put("relationVersion", relation == null ? null : relation.relationVersion());
        payload.put("correlationId", correlationId);
        payload.put("causationId", decision.analysisId());
        payload.put("decidedAt", decision.decidedAt());
        insert(
                messageId,
                "CAUSAL_DECISION",
                decision.decisionId(),
                1,
                DECISION_TYPE,
                decision.hypothesisId().toString(),
                correlationOf(correlationId, decision),
                decision.analysisId(),
                payload,
                decision.decidedAt());
    }

    @Override
    public void relationChanged(RelationLifecycle.Change change, EventRelation relation, UUID correlationId) {
        var type = switch (change) {
            case ACCEPTED -> "relation.accepted";
            case SUPERSEDED -> "relation.superseded";
            case REVOKED -> "relation.revoked";
            case NONE -> throw new IllegalArgumentException("no relation change to publish");
        };
        var messageId = UUID.randomUUID();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("messageId", messageId);
        payload.put("schemaVersion", 1);
        payload.put("relationId", relation.relationId());
        payload.put("relationVersion", relation.relationVersion());
        payload.put("status", relation.status().name());
        payload.put("hypothesisId", relation.hypothesisId());
        payload.put("sourceEventId", relation.sourceEventId());
        payload.put("targetEventId", relation.targetEventId());
        payload.put("relationType", relation.relationType().name());
        payload.put("decisionId", relation.decisionId());
        payload.put("decisionVersion", relation.decisionVersion());
        payload.put("analysisId", relation.analysisId());
        payload.put("supportScore", relation.supportScore());
        payload.put("scoreKind", DecisionSupportProfile.SCORE_KIND);
        payload.put("scoringPolicyVersion", relation.scoringPolicyVersion());
        payload.put("decisionPolicyVersion", relation.decisionPolicyVersion());
        payload.put("validFrom", relation.validFrom());
        payload.put("validUntil", relation.validUntil());
        payload.put("supersedesVersion", relation.supersedesVersion());
        if (change == RelationLifecycle.Change.SUPERSEDED && relation.supersedesVersion() != null) {
            payload.put("previous", relationVersionHeader(relation.relationId(), relation.supersedesVersion()));
            payload.put("replacement", relationHeader(relation));
        }
        payload.put("correlationId", correlationId);
        insert(
                messageId,
                "EVENT_RELATION",
                relation.relationId(),
                relation.relationVersion(),
                type,
                relation.hypothesisId().toString(),
                correlationId == null ? relation.hypothesisId() : correlationId,
                relation.decisionId(),
                payload,
                relation.validFrom());
    }

    @Override
    public void relationRejected(CausalDecision decision, RelationHypothesis hypothesis, UUID correlationId) {
        var messageId = UUID.randomUUID();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("messageId", messageId);
        payload.put("schemaVersion", 1);
        payload.put("hypothesisId", decision.hypothesisId());
        payload.put("decisionId", decision.decisionId());
        payload.put("decisionVersion", decision.decisionVersion());
        payload.put("analysisId", decision.analysisId());
        payload.put("sourceEventId", hypothesis.identity().sourceEventId());
        payload.put("targetEventId", hypothesis.identity().targetEventId());
        payload.put(
                "reasonCodes", decision.reasonCodes().stream().map(Enum::name).toList());
        payload.put("verificationPolicyVersion", decision.verificationPolicyVersion());
        payload.put("scoringPolicyVersion", decision.scoringPolicyVersion());
        payload.put("decisionPolicyVersion", decision.decisionPolicyVersion());
        payload.put("correlationId", correlationId);
        payload.put("decidedAt", decision.decidedAt());
        // A rejection without an active relation is a hypothesis-level fact, not a relation version.
        insert(
                messageId,
                "RELATION_HYPOTHESIS",
                decision.hypothesisId(),
                decision.decisionVersion(),
                REJECTED_TYPE,
                decision.hypothesisId().toString(),
                correlationOf(correlationId, decision),
                decision.decisionId(),
                payload,
                decision.decidedAt());
    }

    @Override
    public void modelReviewRequested(CausalDecision decision, RelationHypothesis hypothesis, UUID correlationId) {
        if (decision.outcome() != DecisionOutcome.DEFER) {
            throw new IllegalArgumentException("only deferred decisions may request model review");
        }
        var messageId = UUID.randomUUID();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("messageId", messageId);
        payload.put("schemaVersion", 1);
        payload.put("decisionId", decision.decisionId());
        payload.put("decisionVersion", decision.decisionVersion());
        payload.put("hypothesisId", decision.hypothesisId());
        payload.put("analysisId", decision.analysisId());
        payload.put("candidateId", decision.candidateId());
        payload.put("targetGeneration", decision.targetGeneration());
        payload.put("sourceEventId", hypothesis.identity().sourceEventId());
        payload.put("targetEventId", hypothesis.identity().targetEventId());
        payload.put(
                "reasonCodes", decision.reasonCodes().stream().map(Enum::name).toList());
        // The report has IDs, typed dimensions and bounded reason codes only; it deliberately excludes
        // article text, LLM rationale and raw model output. Terra/Sol use it to understand the defer.
        payload.put("verificationReport", decision.verificationReport());
        payload.put("verificationPolicyVersion", decision.verificationPolicyVersion());
        payload.put("decisionPolicyVersion", decision.decisionPolicyVersion());
        payload.put("inputFingerprint", decision.inputFingerprint());
        payload.put("correlationId", correlationId);
        payload.put("causationId", decision.decisionId());
        payload.put("requestedAt", decision.decidedAt());
        insert(
                messageId,
                "CAUSAL_DECISION",
                decision.decisionId(),
                decision.decisionVersion(),
                MODEL_REVIEW_REQUESTED_TYPE,
                decision.hypothesisId().toString(),
                correlationOf(correlationId, decision),
                decision.decisionId(),
                payload,
                decision.decidedAt());
    }

    private static UUID correlationOf(UUID correlationId, CausalDecision decision) {
        return correlationId == null ? decision.hypothesisId() : correlationId;
    }

    private String discoveryOrigin(UUID hypothesisId, UUID candidateId) {
        if (candidateId == null) return "SEARCH";
        return jdbc.sql("""
                SELECT origin FROM relation_hypothesis_discoveries
                WHERE hypothesis_id=:hypothesisId AND candidate_id=:candidateId
                ORDER BY discovered_at DESC LIMIT 1
                """)
                .param("hypothesisId", hypothesisId)
                .param("candidateId", candidateId)
                .query(String.class)
                .optional()
                .orElse("SEARCH");
    }

    private Map<String, Object> relationVersionHeader(UUID relationId, long version) {
        return jdbc.sql("""
                SELECT relation_id, relation_version, status, relation_type,
                       source_event_id, target_event_id, decision_id, decision_version,
                       support_score, decision_policy_version, valid_from
                FROM event_relation_versions WHERE relation_id=:relationId AND relation_version=:version
                """)
                .param("relationId", relationId)
                .param("version", version)
                .query((row, n) -> {
                    var header = new LinkedHashMap<String, Object>();
                    header.put("relationId", row.getObject("relation_id", UUID.class));
                    header.put("relationVersion", row.getLong("relation_version"));
                    header.put("status", "SUPERSEDED");
                    header.put("relationType", row.getString("relation_type"));
                    header.put("sourceEventId", row.getObject("source_event_id", UUID.class));
                    header.put("targetEventId", row.getObject("target_event_id", UUID.class));
                    header.put("decisionId", row.getObject("decision_id", UUID.class));
                    header.put("decisionVersion", row.getLong("decision_version"));
                    header.put("supportScore", row.getDouble("support_score"));
                    header.put("scoreKind", DecisionSupportProfile.SCORE_KIND);
                    header.put("decisionPolicyVersion", row.getString("decision_policy_version"));
                    header.put(
                            "effectiveAt",
                            row.getObject("valid_from", OffsetDateTime.class).toInstant());
                    return (Map<String, Object>) header;
                })
                .single();
    }

    private static Map<String, Object> relationHeader(EventRelation relation) {
        var header = new LinkedHashMap<String, Object>();
        header.put("relationId", relation.relationId());
        header.put("relationVersion", relation.relationVersion());
        header.put("status", relation.status().name());
        header.put("relationType", relation.relationType().name());
        header.put("sourceEventId", relation.sourceEventId());
        header.put("targetEventId", relation.targetEventId());
        header.put("decisionId", relation.decisionId());
        header.put("decisionVersion", relation.decisionVersion());
        header.put("supportScore", relation.supportScore());
        header.put("scoreKind", DecisionSupportProfile.SCORE_KIND);
        header.put("decisionPolicyVersion", relation.decisionPolicyVersion());
        header.put("effectiveAt", relation.validFrom());
        return header;
    }

    private static String name(Enum<?> value) {
        return value == null ? null : value.name();
    }

    private void insert(
            UUID messageId,
            String aggregateType,
            UUID aggregateId,
            long aggregateVersion,
            String eventType,
            String partitionKey,
            UUID correlationId,
            UUID causationId,
            Map<String, Object> payload,
            Instant now) {
        jdbc.sql("""
                INSERT INTO outbox_events (
                    event_id, aggregate_type, aggregate_id, aggregate_version, event_type, topic, partition_key,
                    correlation_id, causation_id, schema_version, payload, status, attempt_count, available_at, created_at
                ) VALUES (:messageId, :aggregateType, :aggregateId, :version, :eventType, :topic, :partitionKey,
                    :correlationId, :causationId, 1, CAST(:payload AS JSONB), 'PENDING', 0, :now, :now)
                ON CONFLICT (aggregate_type, aggregate_id, event_type, aggregate_version) DO NOTHING
                """)
                .param("messageId", messageId)
                .param("aggregateType", aggregateType)
                .param("aggregateId", aggregateId)
                .param("version", aggregateVersion)
                .param("eventType", eventType)
                .param("topic", eventType + ".v1")
                .param("partitionKey", partitionKey)
                .param("correlationId", correlationId)
                .param("causationId", causationId)
                .param("payload", objectMapper.writeValueAsString(payload))
                .param("now", now.atOffset(ZoneOffset.UTC))
                .update();
    }
}
