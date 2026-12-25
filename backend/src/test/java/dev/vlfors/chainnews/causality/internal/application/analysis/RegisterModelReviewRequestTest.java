package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisDetail;
import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisResultReader;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewPublisher;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewRequestStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReview;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class RegisterModelReviewRequestTest {
    private static final UUID SOURCE = new UUID(0, 1);
    private static final UUID TARGET = new UUID(0, 2);

    @Test
    void recordsAndPublishesHardBlockWithoutSchedulingPaidModel() {
        var requests = new RecordingRequests();
        var reviews = new RecordingReviews();
        var publisher = new RecordingPublisher();
        var register = new RegisterModelReviewRequest(requests, reviews, publisher, mock(CausalityTelemetry.class));
        var request = request(List.of("EVIDENCE_TARGET_MISMATCH"));

        assertThat(register.register(request, "{}")).isEqualTo(RegisterModelReviewRequest.Outcome.TECHNICAL_BLOCKED);
        assertThat(requests.technicalBlocked).isTrue();
        assertThat(reviews.review).isNotNull().satisfies(review -> {
            assertThat(review.tier()).isEqualTo(CausalModelTier.LUNA);
            assertThat(review.outcome()).isEqualTo(CausalModelReviewOutcome.TECHNICAL_BLOCKED);
            assertThat(review.hardBlockCodes()).containsExactly("EVIDENCE_TARGET_MISMATCH");
        });
        assertThat(publisher.review).isSameAs(reviews.review);
    }

    @Test
    void groundedAndFactInferencePathsOpenMechanismDiscoveryWithoutPrejudgingTheVerdict() {
        var intermediate = UUID.randomUUID();
        var evidence = catalog(intermediate, "bridge-evidence");
        var unresolved = detail("UNDETERMINED", List.of(), List.of(), List.of(evidence), List.of());
        assertThat(RegisterModelReviewRequest.mechanismDiscoveryEligible(unresolved))
                .isFalse();

        var alternativeOnly = detail(
                "UNDETERMINED",
                List.of(),
                List.of(new CausalAnalysisDetail.AlternativeCause(
                        "alternative", List.of(evidence.evidenceId()), "COMPARABLE")),
                List.of(evidence),
                List.of());
        assertThat(RegisterModelReviewRequest.mechanismDiscoveryEligible(alternativeOnly))
                .isFalse();

        var retrieved = detail(
                "UNDETERMINED",
                List.of(),
                List.of(),
                List.of(evidence),
                List.of(new CausalAnalysisDetail.RetrievedMechanism(
                        List.of(intermediate), List.of(evidence.evidenceId()), 3)));
        assertThat(RegisterModelReviewRequest.mechanismDiscoveryEligible(retrieved))
                .isTrue();
        assertThat(RegisterModelReviewRequest.evidenceClass(retrieved))
                .isEqualTo(ReviewAdmissionPolicy.EvidenceClass.FACT_INFERENCE_PATH);

        var firstLeg = claim(SOURCE, intermediate, "first-leg");
        var secondLeg = claim(intermediate, TARGET, "second-leg");
        var groundedRetrieved = detail(
                "UNDETERMINED",
                List.of(),
                List.of(),
                List.of(evidence, firstLeg, secondLeg),
                List.of(new CausalAnalysisDetail.RetrievedMechanism(
                        List.of(intermediate), List.of(firstLeg.evidenceId(), secondLeg.evidenceId()), 3)));
        assertThat(RegisterModelReviewRequest.mechanismDiscoveryEligible(groundedRetrieved))
                .isTrue();
        assertThat(RegisterModelReviewRequest.evidenceClass(groundedRetrieved))
                .isEqualTo(ReviewAdmissionPolicy.EvidenceClass.FULL_GROUNDED_PATH);

        var grounded = detail(
                "UNDETERMINED",
                List.of(new CausalAnalysisDetail.MechanismStep(
                        1, "s1", "SOURCE", "TARGET", "change", List.of(evidence.evidenceId()), "SUPPORTED", List.of())),
                List.of(),
                List.of(evidence),
                List.of(new CausalAnalysisDetail.RetrievedMechanism(
                        List.of(intermediate), List.of(evidence.evidenceId()), 3)));
        assertThat(RegisterModelReviewRequest.mechanismDiscoveryEligible(grounded))
                .isTrue();
    }

    @Test
    void unresolvedDirectClaimIsNotClassifiedAsExactEvidence() {
        var pending = new CausalAnalysisDetail.CatalogEvidence(
                SOURCE,
                "pending",
                UUID.randomUUID(),
                UUID.randomUUID(),
                "publisher",
                "p".repeat(64),
                1,
                false,
                Instant.parse("2026-11-23T00:00:00Z"),
                "statement",
                "RELATION_CLAIM",
                UUID.randomUUID(),
                SOURCE,
                TARGET,
                "PROPOSITION",
                false,
                "PENDING_TARGET",
                false,
                true,
                "SUPPORTS");
        var unresolved = detail("UNDETERMINED", List.of(), List.of(), List.of(pending), List.of());

        assertThat(RegisterModelReviewRequest.evidenceClass(unresolved))
                .isEqualTo(ReviewAdmissionPolicy.EvidenceClass.SEARCH_HYPOTHESIS);
    }

    @Test
    void reviewableForeignRoleMismatchQueuesTerraThroughMechanismDiscovery() {
        var intermediate = UUID.randomUUID();
        var evidence = catalog(intermediate, "bridge-evidence");
        var firstLeg = claim(SOURCE, intermediate, "first-leg");
        var secondLeg = claim(intermediate, TARGET, "second-leg");
        var detail = detail(
                "UNDETERMINED",
                List.of(),
                List.of(),
                List.of(evidence, firstLeg, secondLeg),
                List.of(new CausalAnalysisDetail.RetrievedMechanism(
                        List.of(intermediate), List.of(firstLeg.evidenceId(), secondLeg.evidenceId()), 4)));
        var requests = new RecordingRequests();
        var reader = new CausalAnalysisResultReader() {
            @Override
            public Optional<CausalAnalysisDetail> findByAnalysisId(UUID analysisId) {
                return analysisId.equals(detail.analysisId()) ? Optional.of(detail) : Optional.empty();
            }
        };
        var register = new RegisterModelReviewRequest(
                requests, new RecordingReviews(), new RecordingPublisher(), mock(CausalityTelemetry.class), reader);
        var request = new ModelReviewRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                detail.hypothesisId(),
                detail.analysisId(),
                detail.candidateId(),
                SOURCE,
                TARGET,
                null,
                detail.inputFingerprint(),
                CausalModelTier.TERRA,
                List.of("FOREIGN_EVIDENCE_ROLE_MISMATCH", "UNDETERMINED_REQUIRES_REVIEW"),
                Instant.parse("2026-11-23T00:00:00Z"));

        assertThat(register.register(request, "{}")).isEqualTo(RegisterModelReviewRequest.Outcome.QUEUED_FOR_TERRA);
        assertThat(requests.admission.outcome()).isEqualTo(ReviewAdmissionDecision.Outcome.PRIMARY);
        assertThat(requests.admission.policyVersion()).isEqualTo(CausalModelEscalationPolicy.VERSION);
    }

    @Test
    void unresolvedLunaResultQueuesTerraRegardlessOfConfidenceOrEvidenceClass() {
        var unrelatedContext = catalog(UUID.randomUUID(), "article-context");
        var detail = detail("UNDETERMINED", List.of(), List.of(), List.of(unrelatedContext), List.of(), 0.93);
        var requests = new RecordingRequests();
        var reader = reader(detail);
        var register = new RegisterModelReviewRequest(
                requests, new RecordingReviews(), new RecordingPublisher(), mock(CausalityTelemetry.class), reader);
        var request = modelReviewRequest(detail);

        assertThat(register.register(request, "{}")).isEqualTo(RegisterModelReviewRequest.Outcome.QUEUED_FOR_TERRA);
        assertThat(requests.admission.auditMember()).isFalse();
    }

    @Test
    void missingAnalysisDetailFailsClosedWithoutQueueingTerra() {
        var requests = new RecordingRequests();
        var reader = new CausalAnalysisResultReader() {
            @Override
            public Optional<CausalAnalysisDetail> findByAnalysisId(UUID analysisId) {
                return Optional.empty();
            }
        };
        var register = new RegisterModelReviewRequest(
                requests, new RecordingReviews(), new RecordingPublisher(), mock(CausalityTelemetry.class), reader);

        assertThat(register.register(request(List.of("UNDETERMINED_REQUIRES_REVIEW")), "{}"))
                .isEqualTo(RegisterModelReviewRequest.Outcome.NOT_ESCALATED);
        assertThat(requests.admission).isNull();
    }

    private static CausalAnalysisDetail detail(
            String conclusion,
            List<CausalAnalysisDetail.MechanismStep> mechanism,
            List<CausalAnalysisDetail.AlternativeCause> alternatives,
            List<CausalAnalysisDetail.CatalogEvidence> catalog,
            List<CausalAnalysisDetail.RetrievedMechanism> retrieved) {
        return detail(conclusion, mechanism, alternatives, catalog, retrieved, 0.3);
    }

    private static CausalAnalysisDetail detail(
            String conclusion,
            List<CausalAnalysisDetail.MechanismStep> mechanism,
            List<CausalAnalysisDetail.AlternativeCause> alternatives,
            List<CausalAnalysisDetail.CatalogEvidence> catalog,
            List<CausalAnalysisDetail.RetrievedMechanism> retrieved,
            double confidence) {
        var at = Instant.parse("2026-11-23T00:00:00Z");
        return new CausalAnalysisDetail(
                2,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "INFLUENCE",
                UUID.randomUUID(),
                1,
                "e".repeat(64),
                UUID.randomUUID(),
                1,
                SOURCE,
                TARGET,
                null,
                null,
                "causal-analysis-v2",
                "b".repeat(64),
                "a".repeat(64),
                "c".repeat(64),
                null,
                null,
                conclusion,
                List.of(),
                confidence,
                mechanism,
                List.of(),
                alternatives,
                List.of(),
                List.of(),
                List.of(),
                "rationale",
                catalog,
                "PASSED",
                null,
                null,
                at,
                UUID.randomUUID(),
                UUID.randomUUID(),
                retrieved);
    }

    private static CausalAnalysisResultReader reader(CausalAnalysisDetail detail) {
        return new CausalAnalysisResultReader() {
            @Override
            public Optional<CausalAnalysisDetail> findByAnalysisId(UUID analysisId) {
                return analysisId.equals(detail.analysisId()) ? Optional.of(detail) : Optional.empty();
            }
        };
    }

    private static ModelReviewRequest modelReviewRequest(CausalAnalysisDetail detail) {
        return new ModelReviewRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                detail.hypothesisId(),
                detail.analysisId(),
                detail.candidateId(),
                SOURCE,
                TARGET,
                null,
                detail.inputFingerprint(),
                CausalModelTier.TERRA,
                List.of("UNDETERMINED_REQUIRES_REVIEW"),
                Instant.parse("2026-11-23T00:00:00Z"));
    }

    private static CausalAnalysisDetail.CatalogEvidence catalog(UUID eventId, String evidenceId) {
        return new CausalAnalysisDetail.CatalogEvidence(
                eventId,
                evidenceId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                "publisher",
                "p".repeat(64),
                1,
                false,
                Instant.parse("2026-11-23T00:00:00Z"),
                "statement");
    }

    private static CausalAnalysisDetail.CatalogEvidence claim(UUID cause, UUID effect, String evidenceId) {
        return new CausalAnalysisDetail.CatalogEvidence(
                cause,
                evidenceId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                "publisher",
                "p".repeat(64),
                1,
                false,
                Instant.parse("2026-11-23T00:00:00Z"),
                "statement",
                "RELATION_CLAIM",
                UUID.randomUUID(),
                cause,
                effect,
                "PROPOSITION",
                false);
    }

    private static ModelReviewRequest request(List<String> codes) {
        return new ModelReviewRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                "a".repeat(64),
                CausalModelTier.TERRA,
                codes,
                Instant.parse("2026-11-06T00:00:00Z"));
    }

    private static final class RecordingRequests implements CausalModelReviewRequestStore {
        private boolean technicalBlocked;
        private ReviewAdmissionDecision admission;

        @Override
        public boolean register(ModelReviewRequest request, String verificationReportJson, boolean technicalBlocked) {
            this.technicalBlocked = technicalBlocked;
            return true;
        }

        @Override
        public boolean register(
                ModelReviewRequest request,
                String verificationReportJson,
                boolean technicalBlocked,
                ReviewAdmissionDecision admission) {
            this.technicalBlocked = technicalBlocked;
            this.admission = admission;
            return true;
        }
    }

    private static final class RecordingReviews implements CausalModelReviewStore {
        private CausalModelReview review;

        @Override
        public Optional<CausalModelReview> find(
                UUID hypothesisId, String inputFingerprint, CausalModelTier tier, String promptVersion) {
            return Optional.empty();
        }

        @Override
        public CausalModelReview recordOrLoad(CausalModelReview review, String reviewKey) {
            this.review = review;
            return review;
        }
    }

    private static final class RecordingPublisher implements CausalModelReviewPublisher {
        private CausalModelReview review;

        @Override
        public void completed(UUID persistedReviewId, ModelReviewRequest request, CausalModelReview review) {
            this.review = review;
        }

        @Override
        public void pendingSol(UUID persistedReviewId, ModelReviewRequest request, CausalModelReview review) {
            throw new AssertionError("registration never queues Sol");
        }
    }
}
