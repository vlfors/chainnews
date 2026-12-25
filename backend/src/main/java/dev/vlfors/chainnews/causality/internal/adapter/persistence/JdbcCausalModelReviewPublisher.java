package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewRequest;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewPublisher;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReview;
import dev.vlfors.chainnews.causality.internal.domain.AnalysisResult;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Transactional notifications for validation and graph; PostgreSQL review data remains authoritative. */
@Repository
class JdbcCausalModelReviewPublisher implements CausalModelReviewPublisher {
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    JdbcCausalModelReviewPublisher(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    public void completed(UUID persistedReviewId, ModelReviewRequest request, CausalModelReview review) {
        publish("causal-model-review.completed", persistedReviewId, request, review);
    }

    @Override
    public void pendingSol(UUID persistedReviewId, ModelReviewRequest request, CausalModelReview review) {
        publish("causal-model-review.pending-sol", persistedReviewId, request, review);
    }

    private void publish(
            String eventType, UUID persistedReviewId, ModelReviewRequest request, CausalModelReview review) {
        var eventId = UUID.randomUUID();
        var payload = new LinkedHashMap<String, Object>();
        var finalVerdict = review.finalAdjudication();
        var schemaVersion = finalVerdict == null ? 1 : 2;
        payload.put("messageId", eventId);
        payload.put("schemaVersion", schemaVersion);
        payload.put("reviewId", persistedReviewId);
        payload.put("priorDecisionId", request.decisionId());
        payload.put("hypothesisId", request.hypothesisId());
        payload.put("candidateId", review.candidateId());
        payload.put("sourceEventId", request.sourceEventId());
        payload.put("targetEventId", request.targetEventId());
        payload.put("tier", review.tier().name());
        payload.put("model", review.model());
        payload.put("inputFingerprint", review.inputFingerprint());
        payload.put(
                "reviewCount",
                jdbc.sql("SELECT count(*) FROM causal_model_reviews WHERE hypothesis_id=:id")
                        .param("id", review.hypothesisId())
                        .query(Long.class)
                        .single());
        payload.put("outcome", review.outcome().name());
        payload.put(
                "relationType",
                review.relationType() == null ? null : review.relationType().name());
        payload.put("confidence", review.confidence());
        payload.put("reviewedAt", review.reviewedAt());
        payload.put("escalationReasonCodes", review.escalationReasonCodes());
        payload.put("decisionReasonCodes", review.decisionReasonCodes());
        payload.put("hardBlockCodes", review.hardBlockCodes());
        payload.put("evidenceIds", review.evidenceIds());
        payload.put("temporalBasis", review.temporalBasis());
        payload.put("mechanismStatus", review.mechanismStatus());
        payload.put("alternativeCauseAssessment", review.alternativeCauseAssessment());
        if (finalVerdict != null) {
            var analysis = jdbc.sql("SELECT result::text FROM causal_analysis_results WHERE analysis_id=:id")
                    .param("id", request.analysisId())
                    .query(String.class)
                    .optional()
                    .map(json -> objectMapper.readValue(json, AnalysisResult.class))
                    .orElse(null);
            var pairBound = analysis != null
                    && analysis.sourceEventId().equals(request.sourceEventId())
                    && analysis.targetEventId().equals(request.targetEventId())
                    && analysis.hypothesisId().equals(request.hypothesisId());
            var cited = cited(finalVerdict);
            var supporting = supporting(finalVerdict);
            var mechanism = mechanism(finalVerdict);
            var counter = new HashSet<>(finalVerdict.counterEvidenceIds());
            var alternatives = new HashSet<String>();
            finalVerdict.alternatives().forEach(alternative -> alternatives.addAll(alternative.evidenceIds()));
            var known = analysis == null
                    ? Map.<String, EvidenceItem>of()
                    : analysis.evidenceCatalog().stream()
                            .collect(Collectors.toMap(
                                    EvidenceItem::evidenceId, Function.identity(), (first, ignored) -> first));
            var evidenceResolved = pairBound
                    && !cited.isEmpty()
                    && known.keySet().containsAll(cited)
                    && cited.stream()
                            .map(known::get)
                            .allMatch(item -> item.provenance() != null
                                    && item.provenance().complete())
                    && supporting.stream()
                            .map(known::get)
                            .allMatch(item -> item != null
                                    && (Set.of(request.sourceEventId(), request.targetEventId())
                                                    .contains(item.eventId())
                                            || mechanism.contains(item.evidenceId()))
                                    && (item.claim() == null
                                            || item.claim().canonicalEvidence()
                                                    && Set.of("BOUND", "LEGACY_BOUND")
                                                            .contains(
                                                                    item.claim().bindingState())));
            var currentSnapshot = analysis != null
                    && jdbc.sql("""
                    SELECT EXISTS (
                        SELECT 1 FROM causal_target_state state
                        WHERE state.current_group_id = :groupId AND state.current_generation = :generation
                    )
                    """)
                            .param("groupId", analysis.groupId())
                            .param("generation", analysis.targetGeneration())
                            .query(Boolean.class)
                            .single();
            payload.put("contractVersion", FinalAdjudication.CONTRACT_VERSION);
            payload.put("evidenceLevel", finalVerdict.evidenceLevel().name());
            payload.put("direction", finalVerdict.direction().name());
            payload.put("evidenceResolved", evidenceResolved);
            payload.put("pairBound", pairBound);
            payload.put("currentSnapshot", currentSnapshot);
            var material = analysis == null ? null : analysis.contextFingerprint();
            payload.put(
                    "materialFingerprint",
                    material != null && material.matches("[0-9a-f]{64}") ? material : request.inputFingerprint());
            payload.put("citedEvidenceIds", cited.stream().sorted().toList());
            payload.put("directionEvidenceIds", finalVerdict.directionEvidenceIds());
            payload.put("supportingEvidenceIds", supporting.stream().sorted().toList());
            payload.put("mechanismEvidenceIds", mechanism.stream().sorted().toList());
            payload.put("counterEvidenceIds", counter.stream().sorted().toList());
            payload.put("alternativeEvidenceIds", alternatives.stream().sorted().toList());
            payload.put(
                    "evidenceCatalog",
                    known.values().stream()
                            .map(item -> {
                                var proof = new LinkedHashMap<String, Object>();
                                proof.put("evidenceId", item.evidenceId());
                                proof.put("eventId", item.eventId());
                                proof.put("mentionId", item.mentionId());
                                proof.put("articleId", item.articleId());
                                proof.put(
                                        "contentHash",
                                        item.provenance() == null
                                                ? null
                                                : item.provenance().contentHash());
                                proof.put(
                                        "startOffset",
                                        item.provenance() == null
                                                ? null
                                                : item.provenance().startOffset());
                                proof.put(
                                        "endOffset",
                                        item.provenance() == null
                                                ? null
                                                : item.provenance().endOffset());
                                proof.put(
                                        "quoteHash",
                                        item.provenance() == null
                                                ? null
                                                : item.provenance().quoteHash());
                                proof.put(
                                        "claimId",
                                        item.claim() == null
                                                ? null
                                                : item.claim().claimId());
                                proof.put(
                                        "causeEventId",
                                        item.claim() == null
                                                ? null
                                                : item.claim().causeEventId());
                                proof.put(
                                        "effectEventId",
                                        item.claim() == null
                                                ? null
                                                : item.claim().effectEventId());
                                proof.put(
                                        "bindingState",
                                        item.claim() == null
                                                ? null
                                                : item.claim().bindingState());
                                proof.put(
                                        "canonical",
                                        item.claim() == null || item.claim().canonicalEvidence());
                                return proof;
                            })
                            .toList());
            payload.put("finalAdjudication", finalVerdict);
        }
        jdbc.sql("""
                INSERT INTO outbox_events (event_id, aggregate_type, aggregate_id, aggregate_version, event_type, topic,
                    partition_key, correlation_id, causation_id, schema_version, payload, status, attempt_count, available_at, created_at)
                VALUES (:eventId, 'CAUSAL_MODEL_REVIEW', :reviewId, 1, :eventType,
                    :topic, :partition, :correlation, :causation, :schemaVersion, CAST(:payload AS JSONB),
                    'PENDING', 0, :now, :now)
                ON CONFLICT (aggregate_type, aggregate_id, event_type, aggregate_version) DO NOTHING
                """)
                .param("eventId", eventId)
                .param("reviewId", persistedReviewId)
                .param("eventType", eventType)
                .param("topic", eventType + ".v" + schemaVersion)
                .param("schemaVersion", schemaVersion)
                .param("partition", request.hypothesisId().toString())
                .param("correlation", request.correlationId())
                .param("causation", request.requestId())
                .param("payload", objectMapper.writeValueAsString(payload))
                .param("now", review.reviewedAt().atOffset(ZoneOffset.UTC))
                .update();
    }

    private static Set<String> cited(FinalAdjudication verdict) {
        var cited = new HashSet<String>();
        cited.addAll(verdict.directionEvidenceIds());
        cited.addAll(verdict.caseEvidenceIds());
        cited.addAll(verdict.counterEvidenceIds());
        cited.addAll(verdict.temporalEvidenceIds());
        verdict.mechanismSteps().forEach(step -> cited.addAll(step.evidenceIds()));
        verdict.alternatives().forEach(alternative -> cited.addAll(alternative.evidenceIds()));
        return Set.copyOf(cited);
    }

    private static Set<String> supporting(FinalAdjudication verdict) {
        var supporting = new HashSet<String>();
        supporting.addAll(verdict.directionEvidenceIds());
        supporting.addAll(verdict.caseEvidenceIds());
        supporting.addAll(verdict.temporalEvidenceIds());
        verdict.mechanismSteps().forEach(step -> supporting.addAll(step.evidenceIds()));
        return Set.copyOf(supporting);
    }

    private static Set<String> mechanism(FinalAdjudication verdict) {
        var mechanism = new HashSet<String>();
        verdict.mechanismSteps().forEach(step -> mechanism.addAll(step.evidenceIds()));
        return Set.copyOf(mechanism);
    }
}
