package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.BenchmarkDispatchFence;
import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisResultReader;
import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisDetail;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelAdjudicator;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewRequestStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewPublisher;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTransactions;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import dev.vlfors.chainnews.causality.internal.application.port.VerificationReportMaterializer;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReview;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Executes at most one leased Terra/Sol adjudication and persists an append-only audit result. */
public final class ProcessModelReview {
    public enum Outcome {
        IDLE,
        COMPLETED,
        RETRY_SCHEDULED,
        BUDGET_BLOCKED
    }

    /** Hard-block code of a review whose provider call was dispatched but never recorded an outcome. */
    public static final String OUTCOME_UNKNOWN_CODE = "PROVIDER_OUTCOME_UNKNOWN";

    private static final String RETRY_EXHAUSTED_CODE = "PROVIDER_RETRY_EXHAUSTED";

    private final CausalModelReviewWorkStore work;
    private final CausalModelReviewPublisher publisher;
    private final CausalModelReviewStore reviews;
    private final CausalModelReviewRequestStore requests;
    private final CausalAnalysisResultReader analysis;
    private final CausalModelAdjudicator adjudicator;
    private final CausalityClock clock;
    private final CausalityTransactions transactions;
    private final Duration lease;
    private final Duration retryDelay;
    private final Duration maxRetryDelay;
    private final int maxAttempts;
    private final CausalityTelemetry telemetry;
    private final CausalModelEscalationPolicy policy = new CausalModelEscalationPolicy();
    private final ModelReviewSpendLimit spendLimit;
    private final int terraMaxInflight;
    private final int solMaxInflight;
    private final VerificationReportMaterializer verificationMaterializer;

    public ProcessModelReview(
            CausalModelReviewWorkStore work,
            CausalModelReviewStore reviews,
            CausalModelReviewPublisher publisher,
            CausalModelReviewRequestStore requests,
            CausalAnalysisResultReader analysis,
            CausalModelAdjudicator adjudicator,
            CausalityClock clock,
            CausalityTransactions transactions,
            Duration lease,
            Duration retryDelay,
            Duration maxRetryDelay,
            int maxAttempts,
            CausalityTelemetry telemetry) {
        this(
                work,
                reviews,
                publisher,
                requests,
                analysis,
                adjudicator,
                clock,
                transactions,
                lease,
                retryDelay,
                maxRetryDelay,
                maxAttempts,
                telemetry,
                ModelReviewSpendLimit.unlimited(),
                4,
                1,
                VerificationReportMaterializer.identity());
    }

    public ProcessModelReview(
            CausalModelReviewWorkStore work,
            CausalModelReviewStore reviews,
            CausalModelReviewPublisher publisher,
            CausalModelReviewRequestStore requests,
            CausalAnalysisResultReader analysis,
            CausalModelAdjudicator adjudicator,
            CausalityClock clock,
            CausalityTransactions transactions,
            Duration lease,
            Duration retryDelay,
            Duration maxRetryDelay,
            int maxAttempts,
            CausalityTelemetry telemetry,
            ModelReviewSpendLimit spendLimit) {
        this(
                work,
                reviews,
                publisher,
                requests,
                analysis,
                adjudicator,
                clock,
                transactions,
                lease,
                retryDelay,
                maxRetryDelay,
                maxAttempts,
                telemetry,
                spendLimit,
                4,
                1,
                VerificationReportMaterializer.identity());
    }

    public ProcessModelReview(
            CausalModelReviewWorkStore work,
            CausalModelReviewStore reviews,
            CausalModelReviewPublisher publisher,
            CausalModelReviewRequestStore requests,
            CausalAnalysisResultReader analysis,
            CausalModelAdjudicator adjudicator,
            CausalityClock clock,
            CausalityTransactions transactions,
            Duration lease,
            Duration retryDelay,
            Duration maxRetryDelay,
            int maxAttempts,
            CausalityTelemetry telemetry,
            ModelReviewSpendLimit spendLimit,
            int terraMaxInflight,
            int solMaxInflight) {
        this(
                work,
                reviews,
                publisher,
                requests,
                analysis,
                adjudicator,
                clock,
                transactions,
                lease,
                retryDelay,
                maxRetryDelay,
                maxAttempts,
                telemetry,
                spendLimit,
                terraMaxInflight,
                solMaxInflight,
                VerificationReportMaterializer.identity());
    }

    public ProcessModelReview(
            CausalModelReviewWorkStore work,
            CausalModelReviewStore reviews,
            CausalModelReviewPublisher publisher,
            CausalModelReviewRequestStore requests,
            CausalAnalysisResultReader analysis,
            CausalModelAdjudicator adjudicator,
            CausalityClock clock,
            CausalityTransactions transactions,
            Duration lease,
            Duration retryDelay,
            Duration maxRetryDelay,
            int maxAttempts,
            CausalityTelemetry telemetry,
            ModelReviewSpendLimit spendLimit,
            int terraMaxInflight,
            int solMaxInflight,
            VerificationReportMaterializer verificationMaterializer) {
        this.spendLimit = Objects.requireNonNull(spendLimit);
        this.work = Objects.requireNonNull(work);
        this.reviews = Objects.requireNonNull(reviews);
        this.publisher = Objects.requireNonNull(publisher);
        this.requests = Objects.requireNonNull(requests);
        this.analysis = Objects.requireNonNull(analysis);
        this.adjudicator = Objects.requireNonNull(adjudicator);
        this.clock = Objects.requireNonNull(clock);
        this.transactions = Objects.requireNonNull(transactions);
        this.lease = Objects.requireNonNull(lease);
        this.retryDelay = Objects.requireNonNull(retryDelay);
        this.maxRetryDelay = Objects.requireNonNull(maxRetryDelay);
        if (maxAttempts <= 0) throw new IllegalArgumentException("maxAttempts must be positive");
        this.maxAttempts = maxAttempts;
        this.telemetry = Objects.requireNonNull(telemetry);
        if (terraMaxInflight <= 0 || solMaxInflight <= 0) {
            throw new IllegalArgumentException("review inflight limits must be positive");
        }
        this.terraMaxInflight = terraMaxInflight;
        this.solMaxInflight = solMaxInflight;
        this.verificationMaterializer = Objects.requireNonNull(verificationMaterializer);
    }

    public Outcome runOnce() {
        var now = clock.now();
        if (!spendLimit.exhausted(now)) {
            var resumed = work.resumeBudgetBlocked(now);
            if (resumed > 0) telemetry.modelReviewQueueTransition("READY", resumed);
        }
        var pending = work.claim(now, lease, terraMaxInflight, solMaxInflight);
        if (pending.isEmpty()) {
            if (spendLimit.exhausted(now)) {
                return Outcome.BUDGET_BLOCKED;
            }
            return Outcome.IDLE;
        }
        var item = pending.orElseThrow();
        var finalSchema = ModelReviewKey.FINAL_SCHEMA.equals(adjudicator.schemaVersion());
        if (!finalSchema) {
            var existing = reviews.find(
                    item.request().hypothesisId(),
                    item.request().inputFingerprint(),
                    item.request().nextTier(),
                    adjudicator.promptVersion());
            if (existing.isPresent()) {
                completeRecorded(item, existing.orElseThrow(), now);
                return Outcome.COMPLETED;
            }
        }
        var detail = analysis.findByAnalysisId(item.request().analysisId());
        if (detail.isEmpty()) {
            recordTechnical(item, List.of("ANALYSIS_NOT_FOUND"), now, null);
            return Outcome.COMPLETED;
        }
        var request0 = item.request();
        var reviewKey = ModelReviewKey.ofReview(
                detail.orElseThrow(),
                request0.nextTier(),
                adjudicator.model(request0.nextTier()),
                adjudicator.promptVersion(),
                adjudicator.schemaVersion(),
                request0.escalationReasonCodes(),
                verificationMaterializer.material(item.verificationReportJson()));
        if (finalSchema) {
            var recorded = reviews.findFinal(
                    request0.hypothesisId(),
                    adjudicator.model(request0.nextTier()),
                    adjudicator.schemaVersion(),
                    reviewKey);
            if (recorded.isPresent()) {
                completeRecorded(item, recorded.orElseThrow(), now);
                return Outcome.COMPLETED;
            }
        }
        var earlier = reviews.findByReviewKey(request0.hypothesisId(), request0.nextTier(), reviewKey);
        if (earlier.isPresent()) {
            reuse(item, earlier.orElseThrow(), reviewKey, now);
            return Outcome.COMPLETED;
        }
        var immediate = analysis.findByAnalysisId(request0.analysisId()).orElse(null);
        var superseded = immediate == null
                || !Objects.equals(
                        immediate.inputFingerprint(), detail.orElseThrow().inputFingerprint())
                || immediate.targetGeneration() != detail.orElseThrow().targetGeneration()
                || !analysis.stillCurrent(immediate);
        if (ReviewDispatch.decide(superseded, false) == ReviewDispatch.Action.SUPERSEDED_BEFORE_DISPATCH) {
            recordTechnical(item, List.of("STALE_BEFORE_DISPATCH"), now, finalSchema ? reviewKey : null);
            return Outcome.COMPLETED;
        }
        // Budget governs only a new paid dispatch. Reuse and stale cleanup above remain available while paused.
        if (spendLimit.exhausted(now)) {
            var blocked = work.blockClaimForBudget(item.requestId(), now) ? 1 : 0;
            telemetry.modelReviewQueueTransition("BUDGET_BLOCKED", blocked);
            return Outcome.BUDGET_BLOCKED;
        }
        if (!reviews.claimPayer(request0.hypothesisId(), request0.nextTier(), reviewKey, now, now.plus(lease))) {
            var winner = reviews.findByReviewKey(request0.hypothesisId(), request0.nextTier(), reviewKey);
            if (winner.isPresent()) {
                reuse(item, winner.orElseThrow(), reviewKey, now);
                return Outcome.COMPLETED;
            }
            work.retry(item.requestId(), now.plus(backoff(item.attemptCount())), "PAYER_IN_PROGRESS");
            return Outcome.RETRY_SCHEDULED;
        }
        var providerAttempt = work.beginProviderAttempt(item.requestId(), now);
        ModelReviewVerdict verdict;
        try {
            verdict = adjudicator.adjudicate(item, detail.orElseThrow());
            if (verdict.finalAdjudication() != null) {
                var request = item.request();
                FinalReviewAuthority.requireFinal(
                        request.nextTier(),
                        request.previousReviewId() != null
                                || !request.escalationReasonCodes().isEmpty());
                FinalAdjudicationContract.check(
                        verdict.finalAdjudication(),
                        request.sourceEventId(),
                        request.targetEventId(),
                        detail.orElseThrow().evidenceCatalog().stream()
                                .map(itemEvidence -> new FinalAdjudicationContract.CitedEvidence(
                                        itemEvidence.evidenceId(),
                                        itemEvidence.causeEventId(),
                                        itemEvidence.effectEventId()))
                                .toList());
            } else {
                validateHardChecks(verdict, detail.orElseThrow());
            }
        } catch (PaidBudgetBlockedException blocked) {
            reviews.releasePayer(request0.hypothesisId(), request0.nextTier(), reviewKey);
            work.cancelProviderAttemptForBudget(item.requestId(), now);
            var changed = work.blockClaimForBudget(item.requestId(), now) ? 1 : 0;
            telemetry.modelReviewQueueTransition("BUDGET_BLOCKED", changed);
            return Outcome.BUDGET_BLOCKED;
        } catch (ProviderOutcomeUnknownException unknown) {
            reviews.releasePayer(request0.hypothesisId(), request0.nextTier(), reviewKey);
            // Terminal without automatic redrive: only scheduleUnknownOutcomeRedrive may pay for another call.
            recordTechnical(item, List.of(OUTCOME_UNKNOWN_CODE), now, finalSchema ? reviewKey : null);
            return Outcome.COMPLETED;
        } catch (RuntimeException failed) {
            reviews.releasePayer(request0.hypothesisId(), request0.nextTier(), reviewKey);
            if (!retryable(failed) || providerAttempt >= maxAttempts) {
                recordTechnical(item, blockCodes(failed), now, finalSchema ? reviewKey : null);
                return Outcome.COMPLETED;
            }
            work.retry(item.requestId(), now.plus(backoff(providerAttempt)), ProviderFailureCode.classify(failed));
            return Outcome.RETRY_SCHEDULED;
        }
        var latest = analysis.findByAnalysisId(request0.analysisId()).orElse(null);
        var staleAfterCall = latest == null
                || !Objects.equals(
                        latest.inputFingerprint(), detail.orElseThrow().inputFingerprint())
                || latest.targetGeneration() != detail.orElseThrow().targetGeneration()
                || !analysis.stillCurrent(latest);
        if (staleAfterCall) {
            reviews.releasePayer(request0.hypothesisId(), request0.nextTier(), reviewKey);
            telemetry.modelReviewDispatch("STALE_BEFORE_PERSISTENCE");
            recordTechnical(item, List.of("STALE_BEFORE_PERSISTENCE"), now, finalSchema ? reviewKey : null);
            return Outcome.COMPLETED;
        }
        // Persistence failures propagate: the lease expires and the next claim completes from the stored review.
        // Catching them here would publish TECHNICAL_BLOCKED under the id of an already recorded verdict.
        var request = item.request();
        var review = new CausalModelReview(
                UUID.randomUUID(),
                request.hypothesisId(),
                request.candidateId(),
                request.analysisId(),
                request.previousReviewId(),
                request.nextTier(),
                adjudicator.model(request.nextTier()),
                adjudicator.promptVersion(),
                adjudicator.schemaVersion(),
                request.inputFingerprint(),
                verdict.outcome(),
                verdict.relationType(),
                verdict.confidence(),
                request.escalationReasonCodes(),
                decisionReasons(request, verdict, detail.orElseThrow()),
                List.of(),
                verdict.evidenceIds(),
                verdict.temporalBasis(),
                verdict.mechanismStatus(),
                verdict.alternativeCauseAssessment(),
                verdict.rationale(),
                now,
                request.correlationId(),
                request.requestId(),
                verdict.finalAdjudication());
        var persisted = reviews.recordOrLoad(review, finalSchema ? reviewKey : null);
        if (persisted.reviewId().equals(review.reviewId())) {
            telemetry.modelReview(review.tier().name(), review.outcome().name());
            reviews.recordReviewKey(
                    persisted.reviewId(), request.hypothesisId(), request.nextTier(), reviewKey, null, now);
        }
        completeRecorded(item, persisted, now);
        return Outcome.COMPLETED;
    }

    /**
     * REL-61: the same pair question was already answered by this tier, model and prompt, so its verdict is copied
     * into a new review of this request (same verdict and reasons, this analysis and request) without a model call.
     * Conflict routing to Sol works as for a fresh review, and Sol in turn reuses its own earlier verdict.
     */
    private void reuse(PendingModelReview item, CausalModelReview earlier, String reviewKey, Instant now) {
        var request = item.request();
        var review = new CausalModelReview(
                UUID.randomUUID(),
                request.hypothesisId(),
                request.candidateId(),
                request.analysisId(),
                request.previousReviewId(),
                request.nextTier(),
                earlier.model(),
                earlier.promptVersion(),
                earlier.schemaVersion(),
                request.inputFingerprint(),
                earlier.outcome(),
                earlier.relationType(),
                earlier.confidence(),
                request.escalationReasonCodes(),
                earlier.decisionReasonCodes(),
                earlier.hardBlockCodes(),
                earlier.evidenceIds(),
                earlier.temporalBasis(),
                earlier.mechanismStatus(),
                earlier.alternativeCauseAssessment(),
                earlier.rationale(),
                now,
                request.correlationId(),
                request.requestId(),
                earlier.finalAdjudication());
        var persisted = reviews.recordOrLoad(
                review, ModelReviewKey.FINAL_SCHEMA.equals(adjudicator.schemaVersion()) ? reviewKey : null);
        if (persisted.reviewId().equals(review.reviewId())) {
            telemetry.modelReview(review.tier().name(), "REUSED");
            reviews.recordReviewKey(
                    persisted.reviewId(),
                    request.hypothesisId(),
                    request.nextTier(),
                    reviewKey,
                    earlier.reviewId(),
                    now);
        }
        completeRecorded(item, persisted, now);
    }

    /** Reopens one due terminal provider failure as a new immutable request generation. */
    public boolean redriveTechnical() {
        return work.redriveTechnical(clock.now(), maxAttempts);
    }

    /**
     * Operator decision to pay again for calls whose outcome is unknown: marks them due, and the regular
     * {@link #redriveTechnical()} copies each into a new request generation with a new fingerprint, so the old
     * call fence stays intact and the generation cap still applies.
     *
     * @param requestId one request, or {@code null} for the oldest {@code limit} ones
     * @return how many requests were scheduled
     */
    public int scheduleUnknownOutcomeRedrive(UUID requestId, int limit) {
        if (limit <= 0 || limit > 1_000) throw new IllegalArgumentException("limit must be within 1..1000");
        return work.scheduleRedrive(OUTCOME_UNKNOWN_CODE, requestId, clock.now(), limit, maxAttempts);
    }

    private List<String> blockCodes(RuntimeException failed) {
        if (failed instanceof ReviewSchemaException schema) return schema.codes();
        if (failed instanceof SemanticContractException semantic) return semantic.codes();
        if (retryable(failed)) {
            return List.of(RETRY_EXHAUSTED_CODE, ProviderFailureCode.classify(failed));
        }
        var code = "ADJUDICATOR_" + failed.getClass().getSimpleName().toUpperCase();
        if (failed instanceof CausalityContractException
                && failed.getMessage() != null
                && !failed.getMessage().isBlank()) {
            return List.of(code, failed.getMessage());
        }
        return List.of(code);
    }

    private void recordTechnical(PendingModelReview item, List<String> codes, Instant now, String reviewKey) {
        var request = item.request();
        var review = new CausalModelReview(
                UUID.randomUUID(),
                request.hypothesisId(),
                request.candidateId(),
                request.analysisId(),
                request.previousReviewId(),
                request.nextTier(),
                adjudicator.model(request.nextTier()),
                adjudicator.promptVersion(),
                adjudicator.schemaVersion(),
                request.inputFingerprint(),
                CausalModelReviewOutcome.TECHNICAL_BLOCKED,
                null,
                null,
                request.escalationReasonCodes(),
                List.of(),
                codes,
                List.of(),
                null,
                null,
                null,
                null,
                now,
                request.correlationId(),
                request.requestId(),
                null);
        var persisted = reviews.recordOrLoad(review, reviewKey);
        if (!persisted.reviewId().equals(review.reviewId())) {
            completeRecorded(item, persisted, now);
            return;
        }
        telemetry.modelReview(review.tier().name(), review.outcome().name());
        review.hardBlockCodes().forEach(telemetry::modelHardBlock);
        completeTechnical(item, persisted, now, codes.getFirst());
    }

    private void completeTechnical(PendingModelReview item, CausalModelReview review, Instant now, String code) {
        var request = item.request();
        var redriveAt = RETRY_EXHAUSTED_CODE.equals(code) ? review.reviewedAt().plus(maxRetryDelay) : null;
        transactions.run(() -> {
            publisher.completed(review.reviewId(), request, review);
            work.completeTechnical(item.requestId(), now, code, redriveAt);
        });
        BenchmarkDispatchFence.releaseReviewReservation(RegisterModelReviewRequest.pairKey(request));
    }

    private void completeRecorded(PendingModelReview item, CausalModelReview review, Instant now) {
        if (review.outcome() == CausalModelReviewOutcome.TECHNICAL_BLOCKED) {
            completeTechnical(item, review, now, recoveredBlockCode(review.hardBlockCodes()));
            return;
        }
        var solQueued = new boolean[1];
        transactions.run(() -> {
            var request = item.request();
            var detail = analysis.findByAnalysisId(request.analysisId()).orElse(null);
            var recordedConflicts = review.decisionReasonCodes().stream()
                    .filter(CausalModelEscalationPolicy.CONFLICT_CODES::contains)
                    .toList();
            var computedConflicts = request.nextTier() == CausalModelTier.TERRA && detail != null
                    ? policy.terraConflicts(
                            review.outcome(),
                            review.relationType(),
                            detail.assessmentConclusion(),
                            detail.recommendedRelationType())
                    : List.<String>of();
            var arbitrationReasons = Stream.concat(recordedConflicts.stream(), computedConflicts.stream())
                    .distinct()
                    .toList();
            var arbitrate = request.nextTier() == CausalModelTier.TERRA && !arbitrationReasons.isEmpty();
            solQueued[0] = arbitrate;
            if (arbitrate) {
                var reasons = Stream.concat(request.escalationReasonCodes().stream(), arbitrationReasons.stream())
                        .distinct()
                        .toList();
                var next = new ModelReviewRequest(
                        UUID.randomUUID(),
                        request.decisionId(),
                        request.hypothesisId(),
                        request.analysisId(),
                        request.candidateId(),
                        request.sourceEventId(),
                        request.targetEventId(),
                        review.reviewId(),
                        request.inputFingerprint(),
                        CausalModelTier.SOL,
                        reasons,
                        now,
                        request.correlationId(),
                        review.reviewId());
                requests.register(
                        next,
                        item.verificationReportJson(),
                        false,
                        new ReviewAdmissionDecision(
                                ReviewAdmissionDecision.Outcome.PRIMARY,
                                50,
                                arbitrationReasons,
                                SolArbitrationPolicy.VERSION,
                                false));
                arbitrationReasons.forEach(reason -> telemetry.modelEscalation("TERRA", "SOL", reason));
                publisher.pendingSol(review.reviewId(), request, review);
            } else {
                publisher.completed(review.reviewId(), request, review);
            }
            work.complete(item.requestId(), now);
        });
        BenchmarkDispatchFence.completeReview(RegisterModelReviewRequest.pairKey(item.request()), solQueued[0]);
    }

    private List<String> decisionReasons(
            ModelReviewRequest request, ModelReviewVerdict verdict, CausalAnalysisDetail analysis) {
        if (verdict.finalAdjudication() != null || request.nextTier() != CausalModelTier.TERRA) {
            return verdict.reasonCodes();
        }
        var conflicts = policy.terraConflicts(
                verdict.outcome(),
                verdict.relationType(),
                analysis.assessmentConclusion(),
                analysis.recommendedRelationType());
        return Stream.concat(verdict.reasonCodes().stream(), conflicts.stream()).toList();
    }

    private static String recoveredBlockCode(List<String> codes) {
        // Stored codes are sorted, so recover the primary category before supplemental diagnostics.
        return codes.stream()
                .filter(code -> code.startsWith("ADJUDICATOR_") || RETRY_EXHAUSTED_CODE.equals(code))
                .findFirst()
                .orElseGet(() -> codes.stream()
                        .filter(code -> !code.contains(":"))
                        .findFirst()
                        .orElseGet(codes::getFirst));
    }

    private boolean retryable(RuntimeException failed) {
        return failed instanceof ProviderCallException;
    }

    private Duration backoff(int attemptCount) {
        return CausalRetryBackoff.forModelReview(retryDelay, maxRetryDelay, attemptCount);
    }

    /**
     * @deprecated Schema-1 vetoes, including temporal incompatibility. A final verdict is checked by
     * {@link FinalAdjudicationContract}.
     */
    @Deprecated
    private static void validateHardChecks(ModelReviewVerdict verdict, CausalAnalysisDetail analysis) {
        if (verdict.outcome() != CausalModelReviewOutcome.LLM_ACCEPT) return;
        var catalog = analysis.evidenceCatalog().stream()
                .filter(item -> item.evidenceId() != null)
                .collect(Collectors.toMap(
                        CausalAnalysisDetail.CatalogEvidence::evidenceId, item -> item, (first, ignored) -> first));
        if (!catalog.keySet().containsAll(verdict.evidenceIds())) {
            throw new CausalityContractException("LLM accept references evidence outside the immutable catalog");
        }
        var cited = verdict.evidenceIds().stream().map(catalog::get).toList();
        if (cited.stream().anyMatch(item -> item.claimId() != null && !linksPair(item, analysis))) {
            throw new CausalityContractException("LLM accept cites a relation claim of another pair or direction");
        }
        var plausibility =
                analysis.temporal() == null ? null : analysis.temporal().plausibility();
        if (plausibility == null || "INCOMPATIBLE".equals(plausibility)) {
            throw new CausalityContractException("LLM accept contradicts the deterministic temporal result");
        }
        var admissible = switch (verdict.temporalBasis()) {
            case "COMPATIBLE" -> "COMPATIBLE".equals(plausibility);
            case "EXPLICIT_RELATION_CLAIM" ->
                cited.stream()
                        .anyMatch(item -> item.claimId() != null
                                && "EXPLICIT".equals(item.claimKind())
                                && !Boolean.TRUE.equals(item.hedged()));
            default -> false;
        };
        if (!admissible) throw new CausalityContractException("LLM accept has no admissible temporal basis");
    }

    private static boolean linksPair(CausalAnalysisDetail.CatalogEvidence claim, CausalAnalysisDetail analysis) {
        return analysis.sourceEventId().equals(claim.causeEventId())
                && analysis.targetEventId().equals(claim.effectEventId());
    }
}
