package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisDetail;
import dev.vlfors.chainnews.causality.internal.application.analysis.BatchSummary;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAssessmentPublisher;
import dev.vlfors.chainnews.causality.internal.domain.AnalysisResult;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Writes {@code causal-assessment.completed.v2} and {@code causal-analysis.batch-completed.v1} to the
 * shared outbox. The assessment event is a notification: it carries IDs, versions, fingerprints and
 * classification only, never rationale, statements or raw provider response; the immutable detail is
 * read through {@code causality :: analysis-results}. {@code trusted=false} always.
 */
@Repository
class JdbcCausalAssessmentPublisher implements CausalAssessmentPublisher {
    static final String COMPLETED_TYPE = "causal-assessment.completed";
    static final String COMPLETED_TOPIC = CausalAnalysisDetail.COMPLETED_TOPIC;
    static final String BATCH_TYPE = "causal-analysis.batch-completed";
    static final String BATCH_TOPIC = "causal-analysis.batch-completed.v1";

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    JdbcCausalAssessmentPublisher(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    public void completed(AnalysisResult result) {
        var messageId = UUID.randomUUID();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("messageId", messageId);
        payload.put("schemaVersion", CausalAnalysisDetail.CONTRACT_VERSION);
        payload.put("analysisId", result.analysisId());
        payload.put("hypothesisId", result.hypothesisId());
        payload.put("relationFamily", AnalysisResult.RELATION_FAMILY);
        payload.put("batchId", result.batchId());
        payload.put("targetGroupId", result.groupId());
        payload.put("candidateId", result.candidateId());
        payload.put("runId", result.runId());
        payload.put("targetGeneration", result.targetGeneration());
        payload.put("lifecycleVersion", result.candidateLifecycleVersion());
        payload.put("sourceEventId", result.sourceEventId());
        payload.put("targetEventId", result.targetEventId());
        payload.put("source", versions(result.source()));
        payload.put("target", versions(result.target()));
        payload.put("evaluationFingerprint", result.evaluationFingerprint());
        payload.put("contextFingerprint", result.contextFingerprint());
        payload.put("inputFingerprint", result.inputFingerprint());
        payload.put("analysisVersion", result.analysisVersion());
        payload.put("temporalPolicyVersion", result.temporalPolicyVersion());
        payload.put("promptVersion", result.analyzer().promptVersion());
        payload.put("analysisSchemaVersion", result.analyzer().schemaVersion());
        payload.put("temporalPlausibility", result.temporal().plausibility().name());
        payload.put("assessmentConclusion", result.assessment().conclusion().name());
        payload.put(
                "recommendedRelationType",
                result.assessment().recommendedRelationType() == null
                        ? null
                        : result.assessment().recommendedRelationType().name());
        payload.put("qualityStatus", result.qualityStatus().name());
        payload.put("reusedFromAnalysisId", result.reusedFromAnalysisId());
        payload.put("trusted", false);
        payload.put("correlationId", result.correlationId());
        payload.put("causationId", result.causationId());
        payload.put("completedAt", result.completedAt());
        insert(
                messageId,
                "CAUSAL_ASSESSMENT",
                result.analysisId(),
                COMPLETED_TYPE,
                COMPLETED_TOPIC,
                result.targetEventId().toString(),
                result.correlationId(),
                result.causationId(),
                CausalAnalysisDetail.CONTRACT_VERSION,
                payload);
    }

    @Override
    public void batchCompleted(BatchSummary summary) {
        var messageId = UUID.randomUUID();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("messageId", messageId);
        payload.put("schemaVersion", 1);
        payload.put("batchId", summary.batchId());
        payload.put("batchFingerprint", summary.batchFingerprint());
        payload.put("route", summary.route().name());
        payload.put("resourceVersions", summary.resourceVersions());
        payload.put("targets", summary.targets());
        payload.put("pairs", summary.pairs());
        payload.put("completed", summary.completed());
        payload.put("skipped", summary.skipped());
        payload.put("stale", summary.stale());
        payload.put("invalid", summary.invalid());
        payload.put("failed", summary.failed());
        payload.put("status", summary.status());
        insert(
                messageId,
                "CAUSAL_ANALYSIS_BATCH",
                summary.batchId(),
                BATCH_TYPE,
                BATCH_TOPIC,
                summary.batchId().toString(),
                summary.correlationId(),
                summary.correlationId(),
                1,
                payload);
    }

    private static Map<String, Object> versions(AnalysisResult.EventVersions versions) {
        var result = new LinkedHashMap<String, Object>();
        result.put("factsVersion", versions.factsVersion());
        result.put("requestedMembershipVersion", versions.requestedMembershipVersion());
        result.put("membershipVersion", versions.membershipVersion());
        result.put("evidenceSetFingerprint", versions.evidenceSetFingerprint());
        result.put("evidenceBaseline", versions.evidenceBaseline() ? "BACKFILL" : "EXACT");
        return result;
    }

    private void insert(
            UUID messageId,
            String aggregateType,
            UUID aggregateId,
            String eventType,
            String topic,
            String partitionKey,
            UUID correlationId,
            UUID causationId,
            int schemaVersion,
            Map<String, Object> payload) {
        jdbc.sql("""
                INSERT INTO outbox_events (
                    event_id, aggregate_type, aggregate_id, aggregate_version, event_type, topic, partition_key,
                    correlation_id, causation_id, schema_version, payload, status, attempt_count, available_at, created_at
                ) VALUES (:messageId, :aggregateType, :aggregateId, 1, :eventType, :topic, :partitionKey,
                    :correlationId, :causationId, :schemaVersion, CAST(:payload AS JSONB), 'PENDING', 0, :now, :now)
                ON CONFLICT (aggregate_type, aggregate_id, event_type, aggregate_version) DO NOTHING
                """)
                .param("messageId", messageId)
                .param("aggregateType", aggregateType)
                .param("aggregateId", aggregateId)
                .param("eventType", eventType)
                .param("topic", topic)
                .param("partitionKey", partitionKey)
                .param("correlationId", correlationId)
                .param("causationId", causationId)
                .param("schemaVersion", schemaVersion)
                .param("payload", objectMapper.writeValueAsString(payload))
                .param("now", Instant.now().atOffset(ZoneOffset.UTC))
                .update();
    }
}
