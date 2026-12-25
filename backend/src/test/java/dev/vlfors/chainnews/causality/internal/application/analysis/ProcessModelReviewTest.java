package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisDetail;
import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisResultReader;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelAdjudicator;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewCallStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewRequestStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewPublisher;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTransactions;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelRelationType;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReview;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import dev.vlfors.chainnews.causality.internal.domain.TechnicalFailure;
import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

class ProcessModelReviewTest {
    private static final Instant NOW = Instant.parse("2026-11-06T00:00:00Z");

    @Test
    void aFinalSchemaDoesNotReturnAnotherModelsReview() {
        var pending = pending(CausalModelTier.TERRA);
        var reviews = new FakeReviews();
        reviews.existing = review(pending.request());
        var calls = new AtomicInteger();
        var worker = processor(
                new FakeWork(pending),
                reviews,
                (request, report, technical) -> true,
                id -> Optional.of(detail(pending.request())),
                adjudicator(ModelReviewKey.FINAL_SCHEMA, (request, ignored) -> {
                    calls.incrementAndGet();
                    return reject();
                }));

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
        assertThat(calls).hasValue(1);
        assertThat(reviews.recordedKey).hasSize(64);
        assertThat(reviews.values)
                .singleElement()
                .satisfies(saved -> assertThat(saved.model()).isEqualTo("terra"));
    }

    @Test
    void theSameFinalIdentityIsReusedWithoutAProviderCall() {
        var pending = pending(CausalModelTier.TERRA);
        var reviews = new FakeReviews();
        reviews.finalHit = review(pending.request());
        var worker = processor(
                new FakeWork(pending),
                reviews,
                (request, report, technical) -> true,
                id -> Optional.of(detail(pending.request())),
                adjudicator(ModelReviewKey.FINAL_SCHEMA, (request, ignored) -> {
                    throw new AssertionError("a stored final identity must not call the provider");
                }));

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
        assertThat(reviews.values).isEmpty();
    }

    @Test
    void reviewWriteConflictUsesStoredVerdictForPublicationAndSolRouting() {
        var item = pending(CausalModelTier.TERRA);
        var request = item.request();
        var stored = review(request);
        var reviews = new FakeReviews();
        reviews.writeConflict = stored;
        var publisher = mock(CausalModelReviewPublisher.class);
        var nextRequests = new ArrayList<ModelReviewRequest>();
        var loaded = detail(
                request, "COMPATIBLE", detail(request).evidenceCatalog().getFirst(), "CONTRIBUTES_TO", "SUPPORTED");
        var worker = processor(
                new FakeWork(item),
                reviews,
                publisher,
                (next, report, technical) -> nextRequests.add(next),
                id -> Optional.of(loaded),
                adjudicator((ignored, analysis) -> accept("COMPATIBLE", "FULLY_GROUNDED", "LOWER")));

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);

        verify(publisher).pendingSol(stored.reviewId(), request, stored);
        verifyNoMoreInteractions(publisher);
        assertThat(nextRequests).singleElement().satisfies(next -> {
            assertThat(next.previousReviewId()).isEqualTo(stored.reviewId());
            assertThat(next.correlationId()).isEqualTo(request.correlationId());
            assertThat(next.escalationReasonCodes()).contains(CausalModelEscalationPolicy.TERRA_REJECTS_LUNA_SUPPORT);
        });
    }

    @Test
    void reviewWriteConflictKeepsUnknownProviderOutcomeWithoutAutomaticRedrive() {
        var item = pending(CausalModelTier.TERRA);
        var request = item.request();
        var stored = new CausalModelReview(
                UUID.randomUUID(),
                request.hypothesisId(),
                request.candidateId(),
                request.analysisId(),
                request.previousReviewId(),
                request.nextTier(),
                "terra",
                "test-prompt",
                "test-schema",
                request.inputFingerprint(),
                CausalModelReviewOutcome.TECHNICAL_BLOCKED,
                null,
                null,
                request.escalationReasonCodes(),
                List.of(),
                List.of(ProcessModelReview.OUTCOME_UNKNOWN_CODE),
                List.of(),
                null,
                null,
                null,
                null,
                NOW);
        var reviews = new FakeReviews();
        reviews.writeConflict = stored;
        var publisher = mock(CausalModelReviewPublisher.class);
        var work = new FakeWork(item);
        var worker = processor(
                work,
                reviews,
                publisher,
                (next, report, technical) -> {
                    throw new AssertionError("technical block must not schedule Sol");
                },
                id -> Optional.of(detail(request)),
                adjudicator((ignored, analysis) -> reject()));

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);

        verify(publisher).completed(stored.reviewId(), request, stored);
        verifyNoMoreInteractions(publisher);
        assertThat(work.technicalCodes).containsExactly(ProcessModelReview.OUTCOME_UNKNOWN_CODE);
        assertThat(work.redriveAt).containsExactly((Instant) null);
    }

    @Test
    void aSupersededAnalysisFinishesBeforeTheProvider() {
        var pending = pending(CausalModelTier.TERRA);
        var work = new FakeWork(pending);
        var reviews = new FakeReviews();
        var loaded = detail(pending.request());
        CausalAnalysisResultReader reader = new CausalAnalysisResultReader() {
            @Override
            public Optional<CausalAnalysisDetail> findByAnalysisId(UUID analysisId) {
                return Optional.of(loaded);
            }

            @Override
            public boolean stillCurrent(CausalAnalysisDetail detail) {
                return false;
            }
        };
        var worker = processor(
                work, reviews, (request, report, technical) -> true, reader, adjudicator((request, ignored) -> {
                    throw new AssertionError("stale work must not call the provider");
                }));

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
        assertThat(reviews.values)
                .singleElement()
                .satisfies(review -> assertThat(review.hardBlockCodes()).containsExactly("STALE_BEFORE_DISPATCH"));
    }

    @Test
    void materialBecomingStaleAfterProviderCallCannotPersistSemanticVerdict() {
        var pending = pending(CausalModelTier.TERRA);
        var work = new FakeWork(pending);
        var reviews = new FakeReviews();
        var loaded = detail(pending.request());
        var checks = new AtomicInteger();
        CausalAnalysisResultReader reader = new CausalAnalysisResultReader() {
            @Override
            public Optional<CausalAnalysisDetail> findByAnalysisId(UUID analysisId) {
                return Optional.of(loaded);
            }

            @Override
            public boolean stillCurrent(CausalAnalysisDetail detail) {
                return checks.incrementAndGet() == 1;
            }
        };
        var providerCalls = new AtomicInteger();
        var worker = processor(
                work, reviews, (request, report, technical) -> true, reader, adjudicator((request, ignored) -> {
                    providerCalls.incrementAndGet();
                    return reject();
                }));

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
        assertThat(providerCalls).hasValue(1);
        assertThat(reviews.values).singleElement().satisfies(review -> {
            assertThat(review.outcome()).isEqualTo(CausalModelReviewOutcome.TECHNICAL_BLOCKED);
            assertThat(review.hardBlockCodes()).containsExactly("STALE_BEFORE_PERSISTENCE");
        });
    }

    @Test
    void missingAnalysisIsRecordedAsTechnicalBlockWithoutCallingModel() {
        var work = new FakeWork(pending(CausalModelTier.TERRA));
        var reviews = new FakeReviews();
        var worker = processor(
                work,
                reviews,
                (request, report, technical) -> true,
                id -> Optional.empty(),
                adjudicator((request, detail) -> {
                    throw new AssertionError("model must not be called");
                }));

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
        assertThat(reviews.values).singleElement().satisfies(review -> {
            assertThat(review.outcome()).isEqualTo(CausalModelReviewOutcome.TECHNICAL_BLOCKED);
            assertThat(review.hardBlockCodes()).containsExactly("ANALYSIS_NOT_FOUND");
        });
        assertThat(work.completed).isEqualTo(List.of(work.item.requestId()));
    }

    @Test
    void terraUnresolvedOfLunaSupportGoesToSolWithThePersistedTerraReviewAsParent() {
        var routed = routed(CausalModelTier.TERRA, "SUPPORTED", "CONTRIBUTES_TO", unresolved());

        assertThat(routed.published).containsExactly("pendingSol");
        assertThat(routed.requests).singleElement().satisfies(next -> {
            assertThat(next.nextTier()).isEqualTo(CausalModelTier.SOL);
            assertThat(next.previousReviewId())
                    .isEqualTo(routed.reviews.values.getFirst().reviewId());
            assertThat(next.escalationReasonCodes())
                    .contains(CausalModelEscalationPolicy.TERRA_UNRESOLVED_LUNA_SUPPORT);
        });
    }

    @Test
    void terraUnresolvedWithoutConflictIsFinalAndNeverCallsSol() {
        var routed = routed(CausalModelTier.TERRA, "UNDETERMINED", null, unresolved());

        assertThat(routed.published).containsExactly("completed");
        assertThat(routed.requests).isEmpty();
    }

    @Test
    void terraRejectOfLunaSupportGoesToSolInsteadOfValidation() {
        var routed = routed(CausalModelTier.TERRA, "SUPPORTED", "CONTRIBUTES_TO", reject());

        assertThat(routed.published).containsExactly("pendingSol");
        assertThat(routed.reviews.values.getFirst().decisionReasonCodes())
                .contains(CausalModelEscalationPolicy.TERRA_REJECTS_LUNA_SUPPORT);
        assertThat(routed.requests).singleElement().satisfies(next -> {
            assertThat(next.nextTier()).isEqualTo(CausalModelTier.SOL);
            assertThat(next.escalationReasonCodes())
                    .containsExactly("TEMPORAL_INDETERMINATE", CausalModelEscalationPolicy.TERRA_REJECTS_LUNA_SUPPORT);
        });
    }

    @Test
    void terraAcceptOfADifferentTypeGoesToSol() {
        var routed =
                routed(CausalModelTier.TERRA, "SUPPORTED", "CAUSES", accept("COMPATIBLE", "FULLY_GROUNDED", "LOWER"));

        assertThat(routed.published).containsExactly("pendingSol");
        assertThat(routed.requests)
                .singleElement()
                .extracting(ModelReviewRequest::nextTier)
                .isEqualTo(CausalModelTier.SOL);
    }

    @Test
    void terraAgreeingWithLunaIsFinal() {
        var routed = routed(
                CausalModelTier.TERRA, "SUPPORTED", "CONTRIBUTES_TO", accept("COMPATIBLE", "FULLY_GROUNDED", "LOWER"));

        assertThat(routed.published).containsExactly("completed");
        assertThat(routed.requests).isEmpty();
    }

    @Test
    void terraDecisionAfterLunaUncertaintyIsFinalEvenWithMaterialAlternativeEvidence() {
        var routed =
                routed(CausalModelTier.TERRA, "UNDETERMINED", null, accept("COMPATIBLE", "FULLY_GROUNDED", "MATERIAL"));

        assertThat(routed.published).containsExactly("completed");
        assertThat(routed.requests).isEmpty();
    }

    @Test
    void solIsFinalEvenWhenItDisagreesWithLuna() {
        var routed = routed(CausalModelTier.SOL, "SUPPORTED", "CONTRIBUTES_TO", reject());

        assertThat(routed.published).containsExactly("completed");
        assertThat(routed.requests).isEmpty();
    }

    @Test
    void recoveredConflictReachesSolWithoutCallingTheModelAgain() {
        var work = new FakeWork(pending(CausalModelTier.TERRA));
        var reviews = new FakeReviews();
        var request = work.item.request();
        reviews.existing = new CausalModelReview(
                UUID.randomUUID(),
                request.hypothesisId(),
                request.candidateId(),
                request.analysisId(),
                null,
                CausalModelTier.TERRA,
                "terra",
                "test-prompt",
                "test-schema",
                request.inputFingerprint(),
                CausalModelReviewOutcome.LLM_REJECT,
                null,
                0.4,
                request.escalationReasonCodes(),
                List.of(CausalModelEscalationPolicy.TERRA_REJECTS_LUNA_SUPPORT),
                List.of(),
                List.of("evidence"),
                "COMPATIBLE",
                "PARTIALLY_GROUNDED",
                "UNKNOWN",
                "Only correlation.",
                NOW);
        var next = new ArrayList<ModelReviewRequest>();
        var worker = processor(
                work,
                reviews,
                (item, report, technical) -> {
                    next.add(item);
                    return true;
                },
                id -> Optional.of(detail(request)),
                adjudicator((item, ignored) -> {
                    throw new AssertionError("persisted result must be reused");
                }));

        worker.runOnce();

        assertThat(next)
                .singleElement()
                .extracting(ModelReviewRequest::nextTier)
                .isEqualTo(CausalModelTier.SOL);
    }

    @Test
    void recoveryPublishesPersistedReviewWithoutCallingTheModelAgain() {
        var work = new FakeWork(pending(CausalModelTier.TERRA));
        var reviews = new FakeReviews();
        reviews.existing = review(work.item.request());
        var worker = processor(
                work,
                reviews,
                (request, report, technical) -> true,
                id -> Optional.of(detail(work.item.request())),
                adjudicator((request, ignored) -> {
                    throw new AssertionError("persisted result must be reused");
                }));

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
        assertThat(reviews.values).isEmpty();
        assertThat(work.completed).containsExactly(work.item.requestId());
    }

    @Test
    void rejectsAcceptThatReferencesEvidenceOutsideImmutableCatalog() {
        var work = new FakeWork(pending(CausalModelTier.TERRA));
        var reviews = new FakeReviews();
        var worker = processor(
                work,
                reviews,
                (request, report, technical) -> true,
                id -> Optional.of(detail(work.item.request())),
                adjudicator((request, ignored) -> new ModelReviewVerdict(
                        CausalModelReviewOutcome.LLM_ACCEPT,
                        CausalModelRelationType.CAUSES,
                        0.9,
                        List.of("SUPPORTED"),
                        List.of("not-in-catalog"),
                        "COMPATIBLE",
                        "FULLY_GROUNDED",
                        "LOWER",
                        "Looks causal.")));

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
        assertThat(reviews.values)
                .singleElement()
                .extracting(CausalModelReview::outcome)
                .isEqualTo(CausalModelReviewOutcome.TECHNICAL_BLOCKED);
    }

    @Test
    void acceptsExplicitClaimDespiteUnknownTimePartialMechanismAndMaterialAlternative() {
        var item = pending(CausalModelTier.TERRA).request();
        var claim = claim(item.sourceEventId(), item.targetEventId(), "EXPLICIT", false);

        assertThat(adjudicated(
                        item,
                        "INDETERMINATE",
                        claim,
                        accept("EXPLICIT_RELATION_CLAIM", "PARTIALLY_GROUNDED", "MATERIAL")))
                .satisfies(review -> {
                    assertThat(review.outcome()).isEqualTo(CausalModelReviewOutcome.LLM_ACCEPT);
                    assertThat(review.mechanismStatus()).isEqualTo("PARTIALLY_GROUNDED");
                    assertThat(review.alternativeCauseAssessment()).isEqualTo("MATERIAL");
                });
    }

    @Test
    void compatibleTimeNeedsNoRelationClaimAndMechanismIsNotAVeto() {
        var item = pending(CausalModelTier.TERRA).request();
        var mention = claim(item.sourceEventId(), item.targetEventId(), null, null);

        assertThat(adjudicated(item, "COMPATIBLE", mention, accept("COMPATIBLE", "NOT_GROUNDED", "UNKNOWN"))
                        .outcome())
                .isEqualTo(CausalModelReviewOutcome.LLM_ACCEPT);
    }

    @Test
    void blocksAcceptWhoseTemporalBasisIsNotDeterministicallyAdmissible() {
        var item = pending(CausalModelTier.TERRA).request();
        var source = item.sourceEventId();
        var target = item.targetEventId();

        assertBlocked(
                item,
                "INDETERMINATE",
                claim(source, target, "EXPLICIT", false),
                accept("COMPATIBLE", "FULLY_GROUNDED", "LOWER"));
        assertBlocked(
                item,
                "INDETERMINATE",
                claim(source, target, "EXPLICIT", false),
                accept("INDETERMINATE", "FULLY_GROUNDED", "LOWER"));
        assertBlocked(
                item,
                "INCOMPATIBLE",
                claim(source, target, "EXPLICIT", false),
                accept("EXPLICIT_RELATION_CLAIM", "FULLY_GROUNDED", "LOWER"));
        assertBlocked(
                item,
                "INDETERMINATE",
                claim(source, target, "EXPLICIT", true),
                accept("EXPLICIT_RELATION_CLAIM", "FULLY_GROUNDED", "LOWER"));
        assertBlocked(
                item,
                "INDETERMINATE",
                claim(source, target, "IMPLIED", false),
                accept("EXPLICIT_RELATION_CLAIM", "FULLY_GROUNDED", "LOWER"));
        assertBlocked(
                item,
                "INDETERMINATE",
                claim(source, target, null, null),
                accept("EXPLICIT_RELATION_CLAIM", "FULLY_GROUNDED", "LOWER"));
    }

    @Test
    void blocksAcceptCitingAClaimOfTheOppositeDirection() {
        var item = pending(CausalModelTier.TERRA).request();

        assertBlocked(
                item,
                "COMPATIBLE",
                claim(item.targetEventId(), item.sourceEventId(), "EXPLICIT", false),
                accept("COMPATIBLE", "FULLY_GROUNDED", "LOWER"));
    }

    @Test
    void providerFailureIsRetriedWithBackoffAndNeverPersistsAReview() {
        for (var attempt : List.of(1, 2)) {
            var work = new FakeWork(pending(CausalModelTier.TERRA, attempt));
            var reviews = new FakeReviews();
            var worker = processor(
                    work,
                    reviews,
                    (request, report, technical) -> true,
                    id -> Optional.of(detail(work.item.request())),
                    adjudicator((request, ignored) -> {
                        throw new ProviderCallException("timeout", null);
                    }));

            assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.RETRY_SCHEDULED);
            assertThat(work.retriedAt).containsExactly(NOW.plusSeconds(10L << (attempt - 1)));
            assertThat(work.retryCodes).containsExactly("PROVIDER_TIMEOUT");
            assertThat(reviews.values).isEmpty();
            assertThat(work.completed).isEmpty();
        }
    }

    @Test
    void aRetriedProviderFailureThenReachesOneSemanticReview() {
        var failed = new FakeWork(pending(CausalModelTier.TERRA, 1));
        var failedReviews = new FakeReviews();
        var failing = processor(
                failed,
                failedReviews,
                (request, report, technical) -> true,
                id -> Optional.of(detail(failed.item.request())),
                adjudicator((request, ignored) -> {
                    throw new ProviderCallException("timeout", null);
                }));
        assertThat(failing.runOnce()).isEqualTo(ProcessModelReview.Outcome.RETRY_SCHEDULED);
        assertThat(failedReviews.values).isEmpty();

        var recovered = new FakeWork(pending(CausalModelTier.TERRA, 2));
        var reviews = new FakeReviews();
        var worker = processor(
                recovered,
                reviews,
                (request, report, technical) -> true,
                id -> Optional.of(detail(recovered.item.request())),
                adjudicator((request, ignored) -> unresolved()));
        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
        assertThat(reviews.values).singleElement().satisfies(review -> {
            assertThat(review.outcome()).isEqualTo(CausalModelReviewOutcome.LLM_UNRESOLVED);
            assertThat(review.hardBlockCodes()).isEmpty();
        });
    }

    @Test
    void exhaustedProviderRetriesBecomeTechnicalBlockWithScheduledRedrive() {
        var work = new FakeWork(pending(CausalModelTier.TERRA, 3));
        var reviews = new FakeReviews();
        var published = new ArrayList<String>();
        var worker = processor(
                work,
                reviews,
                recordingPublisher(published),
                (request, report, technical) -> true,
                id -> Optional.of(detail(work.item.request())),
                adjudicator((request, ignored) -> {
                    throw new ProviderCallException("timeout", null);
                }));

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
        assertThat(reviews.values).singleElement().satisfies(review -> {
            assertThat(review.outcome()).isEqualTo(CausalModelReviewOutcome.TECHNICAL_BLOCKED);
            assertThat(review.hardBlockCodes()).containsExactly("PROVIDER_RETRY_EXHAUSTED", "PROVIDER_TIMEOUT");
            assertThat(TechnicalFailure.classify(review.hardBlockCodes().getFirst())
                            .category())
                    .isEqualTo("retry-exhausted");
            assertThat(review.confidence()).isNull();
        });
        assertThat(work.retriedAt).isEmpty();
        assertThat(work.redriveAt).containsExactly(NOW.plus(Duration.ofMinutes(1)));
        assertThat(published).containsExactly("completed");
    }

    @Test
    void contractErrorIsBlockedImmediatelyWithoutRetryOrRedrive() {
        var work = new FakeWork(pending(CausalModelTier.TERRA, 1));
        var reviews = new FakeReviews();
        var worker = processor(
                work,
                reviews,
                (request, report, technical) -> true,
                id -> Optional.of(detail(work.item.request())),
                adjudicator((request, ignored) -> {
                    throw new CausalityContractException("malformed verdict");
                }));

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
        assertThat(reviews.values).singleElement().satisfies(review -> {
            assertThat(review.outcome()).isEqualTo(CausalModelReviewOutcome.TECHNICAL_BLOCKED);
            assertThat(review.hardBlockCodes())
                    .containsExactly("ADJUDICATOR_CAUSALITYCONTRACTEXCEPTION", "malformed verdict");
        });
        assertThat(work.retriedAt).isEmpty();
        assertThat(work.redriveAt).containsExactly((Instant) null);
    }

    @Test
    void schemaViolationsAreStoredAndAMissingCueDoesNotLookLikeATransportRetry() {
        var work = new FakeWork(pending(CausalModelTier.TERRA, 1));
        var reviews = new FakeReviews();
        var worker = processor(
                work,
                reviews,
                (request, ignored, technical) -> true,
                id -> Optional.of(detail(work.item.request())),
                adjudicator((request, ignored) -> {
                    throw new ReviewSchemaException(List.of("missing confidence"));
                }));

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
        assertThat(reviews.values)
                .singleElement()
                .satisfies(review -> assertThat(review.hardBlockCodes())
                        .contains("SCHEMA_REPAIR_EXHAUSTED", "SCHEMA:missing confidence"));
        assertThat(work.retriedAt).isEmpty();
        assertThat(TechnicalFailure.classify("SCHEMA_REPAIR_EXHAUSTED").category())
                .isEqualTo("response-decode");
    }

    @Test
    void semanticContractCodesAreStoredWithoutRetry() {
        var work = new FakeWork(pending(CausalModelTier.TERRA, 1));
        var reviews = new FakeReviews();
        var fingerprint = "a".repeat(64);
        var worker = processor(
                work,
                reviews,
                (request, ignored, technical) -> true,
                id -> Optional.of(detail(work.item.request())),
                adjudicator((request, ignored) -> {
                    throw new SemanticContractException(
                            "review cites evidence outside the supplied catalog",
                            List.of(
                                    "SEMANTIC_REPAIR_EXHAUSTED",
                                    "SEMANTIC:catalog:" + fingerprint,
                                    "SEMANTIC:allowed:1",
                                    "SEMANTIC:invalid-id:invented"));
                }));

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
        assertThat(reviews.values)
                .singleElement()
                .satisfies(review -> assertThat(review.hardBlockCodes())
                        .contains(
                                "SEMANTIC_REPAIR_EXHAUSTED",
                                "SEMANTIC:invalid-id:invented",
                                "SEMANTIC:allowed:1",
                                "SEMANTIC:catalog:" + fingerprint));
        assertThat(work.retriedAt).isEmpty();
        assertThat(TechnicalFailure.classify("SEMANTIC_REPAIR_EXHAUSTED").category())
                .isEqualTo("semantic-contract");
    }

    @Test
    void completionFailureAfterTheVerdictIsRecordedPropagatesInsteadOfRecordingATechnicalBlock() {
        var work = new FakeWork(pending(CausalModelTier.TERRA));
        var reviews = new FakeReviews();
        var failingOutbox = new CausalModelReviewPublisher() {
            @Override
            public void completed(UUID id, ModelReviewRequest item, CausalModelReview review) {
                throw new IllegalStateException("outbox unavailable");
            }

            @Override
            public void pendingSol(UUID id, ModelReviewRequest item, CausalModelReview review) {}
        };
        var worker = processor(
                work,
                reviews,
                failingOutbox,
                (request, report, technical) -> true,
                id -> Optional.of(detail(
                        work.item.request(),
                        "COMPATIBLE",
                        claim(
                                work.item.request().sourceEventId(),
                                work.item.request().targetEventId(),
                                null,
                                null),
                        "CONTRIBUTES_TO",
                        "SUPPORTED")),
                adjudicator((request, ignored) -> accept("COMPATIBLE", "FULLY_GROUNDED", "LOWER")));

        assertThatThrownBy(worker::runOnce).isInstanceOf(IllegalStateException.class);
        assertThat(reviews.values)
                .as("only the model verdict is recorded; recovery completes it later")
                .singleElement()
                .extracting(CausalModelReview::outcome)
                .isEqualTo(CausalModelReviewOutcome.LLM_ACCEPT);
        assertThat(work.completed).isEmpty();
        assertThat(work.redriveAt).isEmpty();
    }

    @Test
    void exhaustedBudgetPausesBeforePaidDispatchWithoutConsumingAProviderAttempt() {
        var work = new FakeWork(pending(CausalModelTier.TERRA));
        var reviews = new FakeReviews();
        var spent = new ModelReviewSpendLimit(new SpentCalls(), 1.0, 1.0, 1.0, 1.0, 1.0);
        var worker = new ProcessModelReview(
                work,
                reviews,
                recordingPublisher(new ArrayList<>()),
                (request, report, technical) -> true,
                id -> Optional.of(detail(work.item.request())),
                adjudicator((request, ignored) -> {
                    throw new AssertionError("model must not be called");
                }),
                () -> NOW,
                transactions(),
                Duration.ofMinutes(1),
                Duration.ofSeconds(10),
                Duration.ofMinutes(1),
                3,
                mock(CausalityTelemetry.class),
                spent);

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.BUDGET_BLOCKED);
        assertThat(work.claimed).as("the item is inspected for free progress").isTrue();
        assertThat(work.providerAttempts)
                .as("no paid provider attempt is consumed")
                .isZero();
        assertThat(work.budgetBlocked).isTrue();
        assertThat(reviews.values).isEmpty();
    }

    @Test
    void runBudgetStopDuringAdmissionPersistsBudgetBlockedInsteadOfProviderFailure() {
        var work = new FakeWork(pending(CausalModelTier.TERRA));
        var reviews = new FakeReviews();
        var worker = processor(
                work,
                reviews,
                recordingPublisher(new ArrayList<>()),
                (request, report, technical) -> true,
                id -> Optional.of(detail(work.item.request())),
                adjudicator((request, ignored) -> {
                    throw new PaidBudgetBlockedException("RUN_CALL_LIMIT");
                }));

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.BUDGET_BLOCKED);
        assertThat(work.providerAttempts).isZero();
        assertThat(work.budgetBlocked).isTrue();
        assertThat(reviews.values).isEmpty();
    }

    @Test
    void exhaustedBudgetStillCompletesAReadyReuseWithoutCallingTheModel() {
        var work = new FakeWork(pending(CausalModelTier.TERRA));
        var reviews = new FakeReviews();
        reviews.finalHit = review(work.item.request());
        var spent = new ModelReviewSpendLimit(new SpentCalls(), 1.0, 1.0, 1.0, 1.0, 1.0);
        var worker = new ProcessModelReview(
                work,
                reviews,
                recordingPublisher(new ArrayList<>()),
                (request, report, technical) -> true,
                id -> Optional.of(detail(work.item.request())),
                adjudicator(ModelReviewKey.FINAL_SCHEMA, (request, ignored) -> {
                    throw new AssertionError("reuse must not call the model");
                }),
                () -> NOW,
                transactions(),
                Duration.ofMinutes(1),
                Duration.ofSeconds(10),
                Duration.ofMinutes(1),
                3,
                mock(CausalityTelemetry.class),
                spent);

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
        assertThat(work.providerAttempts).isZero();
        assertThat(work.budgetBlocked).isFalse();
    }

    @Test
    void exhaustedBudgetStillSupersedesStaleWorkWithoutCallingTheModel() {
        var work = new FakeWork(pending(CausalModelTier.TERRA));
        var reviews = new FakeReviews();
        var loaded = detail(work.item.request());
        CausalAnalysisResultReader stale = new CausalAnalysisResultReader() {
            @Override
            public Optional<CausalAnalysisDetail> findByAnalysisId(UUID analysisId) {
                return Optional.of(loaded);
            }

            @Override
            public boolean stillCurrent(CausalAnalysisDetail detail) {
                return false;
            }
        };
        var spent = new ModelReviewSpendLimit(new SpentCalls(), 1.0, 1.0, 1.0, 1.0, 1.0);
        var worker = new ProcessModelReview(
                work,
                reviews,
                recordingPublisher(new ArrayList<>()),
                (request, report, technical) -> true,
                stale,
                adjudicator((request, ignored) -> {
                    throw new AssertionError("stale work must not call the model");
                }),
                () -> NOW,
                transactions(),
                Duration.ofMinutes(1),
                Duration.ofSeconds(10),
                Duration.ofMinutes(1),
                3,
                mock(CausalityTelemetry.class),
                spent);

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
        assertThat(work.providerAttempts).isZero();
        assertThat(reviews.values)
                .singleElement()
                .satisfies(review -> assertThat(review.hardBlockCodes()).containsExactly("STALE_BEFORE_DISPATCH"));
    }

    @Test
    void concurrentWorkersShareOnePayerAndMakeOneProviderCall() throws Exception {
        var pending = pending(CausalModelTier.TERRA);
        var reviews = new ConcurrentReviews();
        var providerEntered = new CountDownLatch(1);
        var releaseProvider = new CountDownLatch(1);
        var providerCalls = new AtomicInteger();
        var adjudicator = adjudicator((request, ignored) -> {
            providerCalls.incrementAndGet();
            providerEntered.countDown();
            try {
                if (!releaseProvider.await(5, TimeUnit.SECONDS)) throw new AssertionError("provider release timed out");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
            return reject();
        });
        CausalAnalysisResultReader reader = id -> Optional.of(detail(pending.request()));
        var first =
                processor(new FakeWork(pending), reviews, (request, report, technical) -> true, reader, adjudicator);
        var second =
                processor(new FakeWork(pending), reviews, (request, report, technical) -> true, reader, adjudicator);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var firstResult = executor.submit(first::runOnce);
            assertThat(providerEntered.await(5, TimeUnit.SECONDS)).isTrue();

            assertThat(second.runOnce()).isEqualTo(ProcessModelReview.Outcome.RETRY_SCHEDULED);
            releaseProvider.countDown();

            assertThat(firstResult.get(5, TimeUnit.SECONDS)).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
            assertThat(providerCalls).hasValue(1);
            assertThat(reviews.recordedByKey).hasSize(1);
        } finally {
            releaseProvider.countDown();
            executor.shutdownNow();
        }
    }

    /** One million Terra input tokens: $1 at a $1/M rate. */
    private static final class SpentCalls implements CausalModelReviewCallStore {
        @Override
        public List<TierTokens> tokensSince(Instant since) {
            return List.of(new TierTokens(CausalModelTier.TERRA, 1_000_000, 0));
        }

        @Override
        public Call begin(ModelReviewRequest request, String promptVersion, String model, Instant startedAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void complete(
                ModelReviewRequest request,
                String promptVersion,
                String response,
                Integer inputTokens,
                Integer outputTokens,
                Long cachedInputTokens,
                long latencyMillis,
                Instant completedAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void failed(ModelReviewRequest request, String promptVersion, String errorCode, Instant failedAt) {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    void unknownProviderOutcomeIsATechnicalBlockWithoutAutomaticRedrive() {
        var work = new FakeWork(pending(CausalModelTier.TERRA));
        var reviews = new FakeReviews();
        var worker = processor(
                work,
                reviews,
                (request, report, technical) -> true,
                id -> Optional.of(detail(work.item.request())),
                adjudicator((request, ignored) -> {
                    throw new ProviderOutcomeUnknownException("in flight");
                }));

        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
        assertThat(reviews.values).singleElement().satisfies(review -> {
            assertThat(review.outcome()).isEqualTo(CausalModelReviewOutcome.TECHNICAL_BLOCKED);
            assertThat(review.hardBlockCodes()).containsExactly(ProcessModelReview.OUTCOME_UNKNOWN_CODE);
        });
        assertThat(work.retriedAt).isEmpty();
        assertThat(work.redriveAt).containsExactly((Instant) null);
    }

    @Test
    void operatorRedriveSchedulesOnlyUnknownOutcomesWithinTheGenerationCap() {
        var work = new FakeWork(pending(CausalModelTier.TERRA));
        var worker = processor(
                work,
                new FakeReviews(),
                (request, report, technical) -> true,
                id -> Optional.empty(),
                adjudicator((request, ignored) -> {
                    throw new AssertionError("no call");
                }));
        var requestId = UUID.randomUUID();

        assertThat(worker.scheduleUnknownOutcomeRedrive(requestId, 5)).isEqualTo(1);
        assertThat(work.scheduled)
                .containsExactly(ProcessModelReview.OUTCOME_UNKNOWN_CODE + ":" + requestId + ":" + NOW + ":5:3");
        assertThatThrownBy(() -> worker.scheduleUnknownOutcomeRedrive(null, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void blocksAcceptWhenTheDeterministicTemporalResultIsMissing() {
        var item = pending(CausalModelTier.TERRA).request();

        assertBlocked(
                item,
                null,
                claim(item.sourceEventId(), item.targetEventId(), "EXPLICIT", false),
                accept("EXPLICIT_RELATION_CLAIM", "FULLY_GROUNDED", "LOWER"));
    }

    @Test
    void rejectAndUnresolvedSkipHardChecksBecauseTheyCannotCreateARelation() {
        var item = pending(CausalModelTier.TERRA).request();
        var foreign = new ModelReviewVerdict(
                CausalModelReviewOutcome.LLM_REJECT,
                null,
                0.7,
                List.of("CORRELATION_ONLY"),
                List.of("not-in-catalog"),
                "NONE",
                "NOT_GROUNDED",
                "MATERIAL",
                "No link.");

        assertThat(adjudicated(
                                item,
                                "INCOMPATIBLE",
                                claim(item.sourceEventId(), item.targetEventId(), null, null),
                                foreign)
                        .outcome())
                .isEqualTo(CausalModelReviewOutcome.LLM_REJECT);
    }

    private static CausalModelReviewPublisher recordingPublisher(List<String> published) {
        return new CausalModelReviewPublisher() {
            @Override
            public void completed(UUID id, ModelReviewRequest item, CausalModelReview review) {
                published.add("completed");
            }

            @Override
            public void pendingSol(UUID id, ModelReviewRequest item, CausalModelReview review) {
                published.add("pendingSol");
            }
        };
    }

    private record Routed(List<String> published, List<ModelReviewRequest> requests, FakeReviews reviews) {}

    private static Routed routed(
            CausalModelTier tier, String lunaConclusion, String lunaType, ModelReviewVerdict verdict) {
        var request = pending(CausalModelTier.TERRA).request();
        var previous = tier == CausalModelTier.SOL ? review(request) : null;
        var sent = new ModelReviewRequest(
                request.requestId(),
                request.decisionId(),
                request.hypothesisId(),
                request.analysisId(),
                request.candidateId(),
                request.sourceEventId(),
                request.targetEventId(),
                previous == null ? null : previous.reviewId(),
                request.inputFingerprint(),
                tier,
                request.escalationReasonCodes(),
                NOW);
        var result = new Routed(new ArrayList<>(), new ArrayList<>(), new FakeReviews());
        var publisher = new CausalModelReviewPublisher() {
            @Override
            public void completed(UUID id, ModelReviewRequest item, CausalModelReview review) {
                result.published().add("completed");
            }

            @Override
            public void pendingSol(UUID id, ModelReviewRequest item, CausalModelReview review) {
                result.published().add("pendingSol");
            }
        };
        var evidence = new CausalAnalysisDetail.CatalogEvidence(
                request.sourceEventId(),
                "evidence",
                UUID.randomUUID(),
                UUID.randomUUID(),
                "source",
                "provenance",
                1,
                false,
                NOW,
                "statement");
        processor(
                        new FakeWork(new PendingModelReview(sent, "{}", 1, previous)),
                        result.reviews(),
                        publisher,
                        (next, report, technical) -> {
                            result.requests().add(next);
                            return true;
                        },
                        id -> Optional.of(detail(sent, "COMPATIBLE", evidence, lunaType, lunaConclusion)),
                        adjudicator((ignored, detail) -> verdict))
                .runOnce();
        return result;
    }

    private static ModelReviewVerdict unresolved() {
        return new ModelReviewVerdict(
                CausalModelReviewOutcome.LLM_UNRESOLVED,
                null,
                0.4,
                List.of("TEMPORAL_INDETERMINATE"),
                List.of("evidence"),
                "INDETERMINATE",
                "PARTIALLY_GROUNDED",
                "UNKNOWN",
                "Need stronger evidence.");
    }

    private static ModelReviewVerdict reject() {
        return new ModelReviewVerdict(
                CausalModelReviewOutcome.LLM_REJECT,
                null,
                0.7,
                List.of("CORRELATION_ONLY"),
                List.of("evidence"),
                "COMPATIBLE",
                "NOT_GROUNDED",
                "MATERIAL",
                "Only correlation.");
    }

    private static void assertBlocked(
            ModelReviewRequest request,
            String plausibility,
            CausalAnalysisDetail.CatalogEvidence evidence,
            ModelReviewVerdict verdict) {
        assertThat(adjudicated(request, plausibility, evidence, verdict).outcome())
                .isEqualTo(CausalModelReviewOutcome.TECHNICAL_BLOCKED);
    }

    private static CausalModelReview adjudicated(
            ModelReviewRequest request,
            String plausibility,
            CausalAnalysisDetail.CatalogEvidence evidence,
            ModelReviewVerdict verdict) {
        var reviews = new FakeReviews();
        var worker = processor(
                new FakeWork(new PendingModelReview(request, "{}", 1, null)),
                reviews,
                (next, report, technical) -> true,
                id -> Optional.of(detail(request, plausibility, evidence)),
                adjudicator((ignored, detail) -> verdict));
        worker.runOnce();
        return reviews.values.getFirst();
    }

    private static ModelReviewVerdict accept(String temporalBasis, String mechanism, String alternatives) {
        return new ModelReviewVerdict(
                CausalModelReviewOutcome.LLM_ACCEPT,
                CausalModelRelationType.CONTRIBUTES_TO,
                0.8,
                List.of("SUPPORTED"),
                List.of("evidence"),
                temporalBasis,
                mechanism,
                alternatives,
                "Article states the link.");
    }

    /** A relation claim, or a plain mention when {@code claimKind} is null. */
    private static CausalAnalysisDetail.CatalogEvidence claim(
            UUID cause, UUID effect, String claimKind, Boolean hedged) {
        var relationClaim = claimKind != null;
        return new CausalAnalysisDetail.CatalogEvidence(
                cause,
                "evidence",
                UUID.randomUUID(),
                UUID.randomUUID(),
                "source",
                "provenance",
                1,
                false,
                NOW,
                "statement",
                relationClaim ? "RELATION_CLAIM" : "MENTION",
                relationClaim ? UUID.randomUUID() : null,
                relationClaim ? cause : null,
                relationClaim ? effect : null,
                claimKind,
                hedged);
    }

    private static ProcessModelReview processor(
            CausalModelReviewWorkStore work,
            CausalModelReviewStore reviews,
            CausalModelReviewRequestStore requests,
            CausalAnalysisResultReader analysis,
            CausalModelAdjudicator adjudicator) {
        return processor(
                work,
                reviews,
                new CausalModelReviewPublisher() {
                    @Override
                    public void completed(UUID id, ModelReviewRequest request, CausalModelReview review) {}

                    @Override
                    public void pendingSol(UUID id, ModelReviewRequest request, CausalModelReview review) {}
                },
                requests,
                analysis,
                adjudicator);
    }

    private static ProcessModelReview processor(
            CausalModelReviewWorkStore work,
            CausalModelReviewStore reviews,
            CausalModelReviewPublisher publisher,
            CausalModelReviewRequestStore requests,
            CausalAnalysisResultReader analysis,
            CausalModelAdjudicator adjudicator) {
        return new ProcessModelReview(
                work,
                reviews,
                publisher,
                requests,
                analysis,
                adjudicator,
                () -> NOW,
                transactions(),
                Duration.ofMinutes(1),
                Duration.ofSeconds(10),
                Duration.ofMinutes(1),
                3,
                mock(CausalityTelemetry.class));
    }

    private static CausalityTransactions transactions() {
        return new CausalityTransactions() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }
        };
    }

    private static CausalModelAdjudicator adjudicator(
            BiFunction<PendingModelReview, CausalAnalysisDetail, ModelReviewVerdict> function) {
        return adjudicator("test-schema", function);
    }

    private static CausalModelAdjudicator adjudicator(
            String schema, BiFunction<PendingModelReview, CausalAnalysisDetail, ModelReviewVerdict> function) {
        return new CausalModelAdjudicator() {
            @Override
            public ModelReviewVerdict adjudicate(PendingModelReview request, CausalAnalysisDetail analysis) {
                return function.apply(request, analysis);
            }

            @Override
            public String model(CausalModelTier tier) {
                return tier.name().toLowerCase();
            }

            @Override
            public String promptVersion() {
                return "test-prompt";
            }

            @Override
            public String schemaVersion() {
                return schema;
            }
        };
    }

    private static PendingModelReview pending(CausalModelTier tier) {
        return pending(tier, 1);
    }

    private static PendingModelReview pending(CausalModelTier tier, int attemptCount) {
        var request = new ModelReviewRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                "a".repeat(64),
                tier,
                List.of("TEMPORAL_INDETERMINATE"),
                NOW);
        return new PendingModelReview(request, "{}", attemptCount, null);
    }

    private static CausalAnalysisDetail detail(ModelReviewRequest request) {
        return detail(
                request,
                "COMPATIBLE",
                new CausalAnalysisDetail.CatalogEvidence(
                        request.sourceEventId(),
                        "evidence",
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "source",
                        "provenance",
                        1,
                        false,
                        NOW,
                        "statement"));
    }

    private static CausalAnalysisDetail detail(
            ModelReviewRequest request, String plausibility, CausalAnalysisDetail.CatalogEvidence evidence) {
        return detail(request, plausibility, evidence, null, null);
    }

    private static CausalAnalysisDetail detail(
            ModelReviewRequest request,
            String plausibility,
            CausalAnalysisDetail.CatalogEvidence evidence,
            String lunaType,
            String lunaConclusion) {
        return new CausalAnalysisDetail(
                2,
                request.analysisId(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                request.hypothesisId(),
                "CAUSAL",
                request.candidateId(),
                1,
                "b".repeat(64),
                UUID.randomUUID(),
                1,
                request.sourceEventId(),
                request.targetEventId(),
                null,
                null,
                "causal-analysis-v2",
                "c".repeat(64),
                request.inputFingerprint(),
                "d".repeat(64),
                plausibility == null
                        ? null
                        : new CausalAnalysisDetail.Temporal(
                                "BEFORE", plausibility, 1L, List.of("SOURCE_BEFORE_TARGET"), "temporal-v1"),
                lunaType,
                lunaConclusion,
                List.of(),
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                null,
                List.of(evidence),
                "PASS",
                null,
                null,
                NOW,
                UUID.randomUUID(),
                UUID.randomUUID(),
                List.of());
    }

    private static CausalModelReview review(ModelReviewRequest request) {
        return new CausalModelReview(
                UUID.randomUUID(),
                request.hypothesisId(),
                request.candidateId(),
                request.analysisId(),
                request.previousReviewId(),
                request.nextTier(),
                "terra",
                "test-prompt",
                "test-schema",
                request.inputFingerprint(),
                CausalModelReviewOutcome.LLM_REJECT,
                null,
                0.4,
                request.escalationReasonCodes(),
                List.of("INSUFFICIENT_EVIDENCE"),
                List.of(),
                List.of("evidence"),
                "INDETERMINATE",
                "PARTIALLY_GROUNDED",
                "UNKNOWN",
                "Need stronger evidence.",
                NOW);
    }

    private static final class FakeWork implements CausalModelReviewWorkStore {
        private final PendingModelReview item;
        private boolean claimed;
        private final List<UUID> completed = new ArrayList<>();
        private final List<Instant> retriedAt = new ArrayList<>();
        private final List<String> retryCodes = new ArrayList<>();
        private final List<Instant> redriveAt = new ArrayList<>();
        private boolean budgetBlocked;
        private final List<String> technicalCodes = new ArrayList<>();
        private int providerAttempts;

        private FakeWork(PendingModelReview item) {
            this.item = item;
        }

        @Override
        public Optional<PendingModelReview> claim(Instant now, Duration lease) {
            if (claimed) return Optional.empty();
            claimed = true;
            return Optional.of(item);
        }

        @Override
        public void complete(UUID requestId, Instant completedAt) {
            completed.add(requestId);
        }

        @Override
        public void completeTechnical(UUID requestId, Instant completedAt, String errorCode, Instant nextRedriveAt) {
            completed.add(requestId);
            technicalCodes.add(errorCode);
            redriveAt.add(nextRedriveAt);
        }

        @Override
        public void retry(UUID requestId, Instant availableAt, String errorCode) {
            retriedAt.add(availableAt);
            retryCodes.add(errorCode);
        }

        @Override
        public boolean redriveTechnical(Instant now, int maxRedriveGenerations) {
            return false;
        }

        @Override
        public int blockForBudget(Instant now) {
            budgetBlocked = true;
            return 1;
        }

        @Override
        public boolean blockClaimForBudget(UUID requestId, Instant now) {
            budgetBlocked = true;
            return true;
        }

        @Override
        public int beginProviderAttempt(UUID requestId, Instant now) {
            providerAttempts++;
            return item.attemptCount();
        }

        @Override
        public void cancelProviderAttemptForBudget(UUID requestId, Instant now) {
            providerAttempts--;
        }

        @Override
        public int scheduleRedrive(String errorCode, UUID requestId, Instant at, int limit, int maxGenerations) {
            scheduled.add(errorCode + ":" + requestId + ":" + at + ":" + limit + ":" + maxGenerations);
            return 1;
        }

        private final List<String> scheduled = new ArrayList<>();
    }

    private static final class FakeReviews implements CausalModelReviewStore {
        private final List<CausalModelReview> values = new ArrayList<>();
        private CausalModelReview existing;
        private CausalModelReview finalHit;
        private CausalModelReview writeConflict;
        private String recordedKey;

        @Override
        public Optional<CausalModelReview> find(
                UUID hypothesisId, String inputFingerprint, CausalModelTier tier, String promptVersion) {
            return Optional.ofNullable(existing);
        }

        @Override
        public Optional<CausalModelReview> findFinal(
                UUID hypothesisId, String model, String schemaVersion, String reviewKey) {
            return Optional.ofNullable(finalHit);
        }

        @Override
        public CausalModelReview recordOrLoad(CausalModelReview review, String reviewKey) {
            recordedKey = reviewKey;
            if (writeConflict != null) return writeConflict;
            values.add(review);
            return review;
        }
    }

    private static final class ConcurrentReviews implements CausalModelReviewStore {
        private final AtomicBoolean payer = new AtomicBoolean();
        private final Map<UUID, CausalModelReview> recordedById = new ConcurrentHashMap<>();
        private final Map<String, CausalModelReview> recordedByKey = new ConcurrentHashMap<>();

        @Override
        public Optional<CausalModelReview> find(
                UUID hypothesisId, String inputFingerprint, CausalModelTier tier, String promptVersion) {
            return Optional.empty();
        }

        @Override
        public Optional<CausalModelReview> findByReviewKey(UUID hypothesisId, CausalModelTier tier, String reviewKey) {
            return Optional.ofNullable(recordedByKey.get(reviewKey));
        }

        @Override
        public boolean claimPayer(
                UUID hypothesisId, CausalModelTier tier, String reviewKey, Instant at, Instant leaseUntil) {
            return payer.compareAndSet(false, true);
        }

        @Override
        public CausalModelReview recordOrLoad(CausalModelReview review, String reviewKey) {
            recordedById.put(review.reviewId(), review);
            return review;
        }

        @Override
        public void recordReviewKey(
                UUID reviewId,
                UUID hypothesisId,
                CausalModelTier tier,
                String reviewKey,
                UUID reusedFromReviewId,
                Instant recordedAt) {
            recordedByKey.put(reviewKey, recordedById.get(reviewId));
        }
    }
}
