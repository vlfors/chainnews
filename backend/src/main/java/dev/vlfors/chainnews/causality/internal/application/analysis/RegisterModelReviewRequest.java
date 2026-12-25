package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.BenchmarkDispatchFence;
import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisDetail;
import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisResultReader;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewRequestStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewPublisher;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReview;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Applies the Luna result's deterministic verification outcome before any stronger model is called. */
public final class RegisterModelReviewRequest {
    public enum Outcome {
        QUEUED_FOR_TERRA,
        TECHNICAL_BLOCKED,
        NOT_ESCALATED,
        DUPLICATE
    }

    private final CausalModelReviewRequestStore store;
    private final CausalModelReviewStore reviews;
    private final CausalModelReviewPublisher publisher;
    private final CausalModelEscalationPolicy policy = new CausalModelEscalationPolicy();
    private final CausalityTelemetry telemetry;
    private final CausalAnalysisResultReader analysis;

    public RegisterModelReviewRequest(
            CausalModelReviewRequestStore store,
            CausalModelReviewStore reviews,
            CausalModelReviewPublisher publisher,
            CausalityTelemetry telemetry) {
        this(store, reviews, publisher, telemetry, null);
    }

    public RegisterModelReviewRequest(
            CausalModelReviewRequestStore store,
            CausalModelReviewStore reviews,
            CausalModelReviewPublisher publisher,
            CausalityTelemetry telemetry,
            CausalAnalysisResultReader analysis) {
        this.store = Objects.requireNonNull(store);
        this.reviews = Objects.requireNonNull(reviews);
        this.publisher = Objects.requireNonNull(publisher);
        this.telemetry = Objects.requireNonNull(telemetry);
        this.analysis = analysis;
    }

    public Outcome register(ModelReviewRequest request, String verificationReportJson) {
        Objects.requireNonNull(request);
        if (verificationReportJson == null || verificationReportJson.isBlank()) {
            throw new CausalityContractException("model review request has no verification report");
        }
        var routing = policy.route(CausalModelTier.LUNA, request.escalationReasonCodes());
        var technical = routing.terminalOutcome() == CausalModelReviewOutcome.TECHNICAL_BLOCKED;
        if (technical) {
            store.register(request, verificationReportJson, true);
            var review = new CausalModelReview(
                    UUID.randomUUID(),
                    request.hypothesisId(),
                    request.candidateId(),
                    request.analysisId(),
                    request.previousReviewId(),
                    CausalModelTier.LUNA,
                    "luna-policy-gate",
                    "causal-policy-v1",
                    "causal-model-review-v1",
                    request.inputFingerprint(),
                    CausalModelReviewOutcome.TECHNICAL_BLOCKED,
                    null,
                    null,
                    request.escalationReasonCodes(),
                    List.of(),
                    routing.reasonCodes(),
                    List.of(),
                    null,
                    null,
                    null,
                    null,
                    request.requestedAt(),
                    request.correlationId(),
                    request.requestId(),
                    null);
            var persisted = reviews.recordOrLoad(review, null);
            if (persisted.reviewId().equals(review.reviewId())) {
                telemetry.modelReview("LUNA", CausalModelReviewOutcome.TECHNICAL_BLOCKED.name());
                routing.reasonCodes().forEach(telemetry::modelHardBlock);
            }
            publisher.completed(persisted.reviewId(), request, persisted);
            BenchmarkDispatchFence.releaseReviewReservation(pairKey(request));
            return Outcome.TECHNICAL_BLOCKED;
        }
        if (routing.nextTier() != CausalModelTier.TERRA) {
            BenchmarkDispatchFence.releaseReviewReservation(pairKey(request));
            return Outcome.NOT_ESCALATED;
        }
        var detail = analysis == null
                ? null
                : analysis.findByAnalysisId(request.analysisId()).orElse(null);
        if (detail == null
                || !analysis.stillCurrent(detail)
                || "DETERMINISTIC".equals(detail.qualityStatus())
                || detail.evidenceCatalog().isEmpty()) {
            telemetry.modelReviewDispatch("ADMISSION_DEFERRED");
            BenchmarkDispatchFence.releaseReviewReservation(pairKey(request));
            return Outcome.NOT_ESCALATED;
        }
        var admission = new ReviewAdmissionDecision(
                ReviewAdmissionDecision.Outcome.PRIMARY,
                100,
                routing.reasonCodes(),
                CausalModelEscalationPolicy.VERSION,
                false);
        if (!store.register(request, verificationReportJson, false, admission)) return Outcome.DUPLICATE;
        telemetry.modelReviewDispatch(admission.outcome().name());
        routing.reasonCodes().forEach(reason -> telemetry.modelEscalation("LUNA", "TERRA", reason));
        return Outcome.QUEUED_FOR_TERRA;
    }

    /**
     * @deprecated Evidence classification for v5 admission only. Use {@link #register} for new reviews.
     */
    @Deprecated
    static ReviewAdmissionPolicy.EvidenceClass evidenceClass(CausalAnalysisDetail detail) {
        var direct = detail.evidenceCatalog().stream()
                .anyMatch(item -> canonicalClaim(item)
                        && detail.sourceEventId().equals(item.causeEventId())
                        && detail.targetEventId().equals(item.effectEventId()));
        if (direct) return ReviewAdmissionPolicy.EvidenceClass.EXACT_RELATION_CLAIM;
        var groundedSteps = detail.mechanismChain().stream()
                .filter(step -> ("SUPPORTED".equals(step.support()) || "PARTIALLY_SUPPORTED".equals(step.support()))
                        && !step.evidenceIds().isEmpty())
                .count();
        if (!detail.mechanismChain().isEmpty()
                && groundedSteps == detail.mechanismChain().size()) {
            return ReviewAdmissionPolicy.EvidenceClass.FULL_GROUNDED_PATH;
        }
        var catalogEvidence = detail.evidenceCatalog().stream()
                .filter(item -> item.evidenceId() != null && canonicalClaim(item))
                .collect(Collectors.toMap(
                        CausalAnalysisDetail.CatalogEvidence::evidenceId, Function.identity(), (left, right) -> left));
        var bestCoverage = 0;
        var bestLegCount = 0;
        for (var path : detail.retrievedMechanisms()) {
            var nodes = new ArrayList<UUID>();
            nodes.add(detail.sourceEventId());
            nodes.addAll(path.intermediateEventIds());
            nodes.add(detail.targetEventId());
            if (nodes.stream().anyMatch(Objects::isNull)
                    || nodes.stream().distinct().count() != nodes.size()) continue;
            var pathEvidence = path.evidenceIds().stream()
                    .map(catalogEvidence::get)
                    .filter(Objects::nonNull)
                    .toList();
            var coverage = 0;
            for (int index = 1; index < nodes.size(); index++) {
                var cause = nodes.get(index - 1);
                var effect = nodes.get(index);
                if (pathEvidence.stream()
                        .anyMatch(item -> cause.equals(item.causeEventId()) && effect.equals(item.effectEventId())))
                    coverage++;
            }
            if (coverage > bestCoverage) {
                bestCoverage = coverage;
                bestLegCount = nodes.size() - 1;
            }
        }
        if (bestCoverage > 0 && bestCoverage == bestLegCount) {
            return ReviewAdmissionPolicy.EvidenceClass.FULL_GROUNDED_PATH;
        }
        if (bestCoverage > 0) return ReviewAdmissionPolicy.EvidenceClass.PARTIAL_PATH;
        if (!detail.retrievedMechanisms().isEmpty()) {
            return ReviewAdmissionPolicy.EvidenceClass.FACT_INFERENCE_PATH;
        }
        return ReviewAdmissionPolicy.EvidenceClass.SEARCH_HYPOTHESIS;
    }

    private static boolean canonicalClaim(CausalAnalysisDetail.CatalogEvidence item) {
        if (item.claimId() == null || Boolean.FALSE.equals(item.canonicalClaimEvidence())) return false;
        if (item.claimKind() != null && item.claimKind().contains("PENDING")) return false;
        return item.claimBindingState() == null
                || "BOUND".equals(item.claimBindingState())
                || "LEGACY_BOUND".equals(item.claimBindingState());
    }

    /** @deprecated Reproduces the v5 discovery decision. Use {@link #register} for new reviews. */
    @Deprecated
    static boolean mechanismDiscoveryEligible(CausalAnalysisDetail detail) {
        if (!"UNDETERMINED".equals(detail.assessmentConclusion())) return false;
        var evidenceClass = evidenceClass(detail);
        return evidenceClass == ReviewAdmissionPolicy.EvidenceClass.FULL_GROUNDED_PATH
                || evidenceClass == ReviewAdmissionPolicy.EvidenceClass.PARTIAL_PATH
                || evidenceClass == ReviewAdmissionPolicy.EvidenceClass.FACT_INFERENCE_PATH;
    }

    public List<String> escalationReasons(ModelReviewRequest request) {
        return policy.route(CausalModelTier.LUNA, request.escalationReasonCodes())
                .reasonCodes();
    }

    static String pairKey(ModelReviewRequest request) {
        return "candidate:" + request.candidateId();
    }
}
