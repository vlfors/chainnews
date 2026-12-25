package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewRequest;
import dev.vlfors.chainnews.causality.internal.application.analysis.ReviewAdmissionDecision;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewRequestStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.time.ZoneOffset;
import java.util.List;

/** Persists the safe validation report before a paid Terra/Sol call can be made. */
@Repository
class JdbcCausalModelReviewRequestStore implements CausalModelReviewRequestStore {
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    JdbcCausalModelReviewRequestStore(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean register(ModelReviewRequest request, String verificationReportJson, boolean technicalBlocked) {
        return register(
                request,
                verificationReportJson,
                technicalBlocked,
                new ReviewAdmissionDecision(
                        ReviewAdmissionDecision.Outcome.PRIMARY, 0, List.of("LEGACY_ADMISSION"), "legacy", false));
    }

    @Override
    public boolean register(
            ModelReviewRequest request,
            String verificationReportJson,
            boolean technicalBlocked,
            ReviewAdmissionDecision admission) {
        return jdbc.sql("""
                INSERT INTO causal_model_review_requests (
                    request_id, decision_id, hypothesis_id, analysis_id, candidate_id, source_event_id, target_event_id, previous_review_id,
                    input_fingerprint, next_tier, escalation_reason_codes, verification_report, status, requested_at,
                    correlation_id, causation_id, admission_outcome, admission_priority,
                    admission_policy_version, recall_audit
                ) VALUES (
                    :requestId, :decisionId, :hypothesisId, :analysisId, :candidateId, :sourceEventId, :targetEventId, :previousReviewId,
                    :inputFingerprint, :nextTier, CAST(:reasonCodes AS JSONB), CAST(:report AS JSONB), :status, :requestedAt,
                    :correlationId, :causationId, :admissionOutcome, :admissionPriority, :admissionPolicy,
                    :recallAudit
                ) ON CONFLICT DO NOTHING
                """)
                        .param("requestId", request.requestId())
                        .param("decisionId", request.decisionId())
                        .param("hypothesisId", request.hypothesisId())
                        .param("analysisId", request.analysisId())
                        .param("candidateId", request.candidateId())
                        .param("sourceEventId", request.sourceEventId())
                        .param("targetEventId", request.targetEventId())
                        .param("previousReviewId", request.previousReviewId())
                        .param("inputFingerprint", request.inputFingerprint())
                        .param("nextTier", request.nextTier().name())
                        .param("reasonCodes", objectMapper.writeValueAsString(request.escalationReasonCodes()))
                        .param("report", verificationReportJson)
                        .param("status", technicalBlocked ? "TECHNICAL_BLOCKED" : "PENDING")
                        .param("correlationId", request.correlationId())
                        .param("causationId", request.causationId())
                        .param("admissionOutcome", admission.outcome().name())
                        .param("admissionPriority", admission.priority())
                        .param("admissionPolicy", admission.policyVersion())
                        .param("recallAudit", admission.auditMember())
                        .param("requestedAt", request.requestedAt().atOffset(ZoneOffset.UTC))
                        .update()
                == 1;
    }
}
