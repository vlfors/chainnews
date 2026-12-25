package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.BenchmarkDispatchFence;
import dev.vlfors.chainnews.causality.analysisresults.CausalEndpointSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.CausalPropositionSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.CausalPublicationPolicy;
import dev.vlfors.chainnews.causality.analysisresults.OpenAssessmentVerification;
import dev.vlfors.chainnews.causality.analysisresults.PropositionAwareDossier;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;
import dev.vlfors.chainnews.causality.internal.application.port.OpenHypothesisWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.PaidWorkWindow;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;
import dev.vlfors.chainnews.causality.internal.domain.TemporalAssessment;
import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class ProcessOpenHypothesisWork {
    public enum Outcome {
        IDLE,
        COMPLETED,
        RETRY_SCHEDULED,
        BUDGET_BLOCKED
    }

    public record Result(Outcome outcome, String budgetReason) {
        private static Result of(Outcome outcome) {
            return new Result(outcome, null);
        }

        private static Result blocked(String reason) {
            return new Result(Outcome.BUDGET_BLOCKED, reason);
        }
    }

    private final OpenHypothesisWorkStore store;
    private final RelationAnalyzer<AnalysisBatchInput, AnalysisBatchOutput> analyzer;
    private final AnalysisSettings settings;
    private final CausalityClock clock;
    private final Duration lease;
    private final Duration retryBaseDelay;
    private final int maxAttempts;
    private final PaidWorkWindow paidWork;

    public ProcessOpenHypothesisWork(
            OpenHypothesisWorkStore store,
            RelationAnalyzer<AnalysisBatchInput, AnalysisBatchOutput> analyzer,
            AnalysisSettings settings,
            CausalityClock clock,
            Duration lease,
            Duration retryBaseDelay,
            int maxAttempts) {
        this(store, analyzer, settings, clock, lease, retryBaseDelay, maxAttempts, PaidWorkWindow.unrestricted());
    }

    public ProcessOpenHypothesisWork(
            OpenHypothesisWorkStore store,
            RelationAnalyzer<AnalysisBatchInput, AnalysisBatchOutput> analyzer,
            AnalysisSettings settings,
            CausalityClock clock,
            Duration lease,
            Duration retryBaseDelay,
            int maxAttempts,
            PaidWorkWindow paidWork) {
        this.store = store;
        this.analyzer = analyzer;
        this.settings = settings;
        this.clock = clock;
        this.lease = lease;
        this.retryBaseDelay = retryBaseDelay;
        this.maxAttempts = maxAttempts;
        this.paidWork = paidWork;
    }

    public Result runOnce() {
        var now = clock.now();
        var window = paidWork.current();
        if (!window.available()) {
            store.blockReady(window.unavailableReason(), now);
            return Result.blocked(window.unavailableReason());
        }
        store.resumeBudgetBlocked(now);
        var claimed = store.claim(clock.now(), lease);
        if (claimed.isEmpty()) return Result.of(Outcome.IDLE);
        var work = claimed.orElseThrow();
        try {
            if (!store.executable(work)) {
                store.completeWithoutAnalysis(work, "STALE_OR_RETIRED", clock.now());
                return Result.of(Outcome.COMPLETED);
            }
            if (work.action() == OpenHypothesisWorkStore.Action.RECONCILE) {
                store.completeWithoutAnalysis(work, "RECONCILED_SELF_PAIR", clock.now());
                return Result.of(Outcome.COMPLETED);
            }
            var snapshot = work.snapshot();
            var timing = PairAdmission.openTiming(snapshot);
            var block = PairAdmission.openBlock(snapshot, timing);
            if (block != null) {
                store.completeWithoutAnalysis(work, block.name(), clock.now());
                return Result.of(Outcome.COMPLETED);
            }
            var analysisId = UUID.randomUUID();
            var prepared = prepare(snapshot, work.paidWorkKey(), analysisId, timing);
            var dossier = PropositionAwareDossier.capture(
                    analysisId, snapshot, Set.copyOf(prepared.evidenceIds().values()));
            store.markProviderDispatched(work, clock.now());
            var output = analyzer.analyze(prepared.input());
            var assessment = validate(output, prepared.evidenceIds());
            var canonical = assessment.mapEvidence(id -> prepared.evidenceIds().get(id));
            var verification = OpenAssessmentVerifier.verify(
                    dossier,
                    canonical,
                    CausalPublicationPolicy.InputState.CURRENT_VALID,
                    new CausalAssessment.Limits(
                            settings.maxMechanismSteps(), settings.maxAlternativeCauses(), settings.maxTextChars()));
            var inputFingerprint = CausalFingerprint.sha256(work.snapshot().materialFingerprint() + "|"
                    + analyzer.descriptor().canonical());
            var verdict = OpenAssessmentVerifier.terminalVerdict(dossier, canonical, verification, timing);
            store.completeAnalysis(
                    work,
                    analysisId,
                    inputFingerprint,
                    canonical,
                    output.call(),
                    dossier,
                    verification,
                    verdict,
                    clock.now());
            if (verdict != null) BenchmarkDispatchFence.releaseReviewReservation("open:" + work.paidWorkKey());
            return Result.of(Outcome.COMPLETED);
        } catch (BenchmarkDispatchFence.BenchmarkDispatchDeferredException deferred) {
            store.defer(work, deferred.reason(), clock.now(), retryBaseDelay);
            return Result.blocked(deferred.reason());
        } catch (PaidBudgetBlockedException blocked) {
            store.defer(work, blocked.reason(), clock.now(), retryBaseDelay);
            return Result.blocked(blocked.reason());
        } catch (RuntimeException failure) {
            store.fail(
                    work,
                    errorCode(failure),
                    clock.now(),
                    CausalRetryBackoff.forJob(retryBaseDelay, work.attemptCount()),
                    maxAttempts);
            return Result.of(Outcome.RETRY_SCHEDULED);
        }
    }

    private Prepared prepare(
            CausalHypothesisSnapshot snapshot, String paidWorkKey, UUID analysisId, TemporalAssessment timing) {
        var source = event("v1", snapshot.source());
        var target = event("v2", snapshot.target());
        var evidence = new ArrayList<AnalysisBatchInput.CatalogEvidence>();
        var ids = new LinkedHashMap<String, String>();
        addEvidence(evidence, ids, "v1", snapshot.source(), "source", settings.standardEvidencePerEvent());
        addEvidence(evidence, ids, "v2", snapshot.target(), "target", settings.standardEvidencePerEvent());
        if (!snapshot.sourceClaimIds().isEmpty()) {
            var claimRef = "e" + (evidence.size() + 1);
            evidence.add(new AnalysisBatchInput.CatalogEvidence(
                    claimRef,
                    "v2",
                    "snapshot",
                    Instant.EPOCH,
                    "und",
                    snapshot.proposition().content(),
                    "RELATION_CLAIM",
                    "v1",
                    "v2",
                    "PROPOSITION",
                    "AUTHOR",
                    null,
                    snapshot.proposition().modality() != CausalPropositionSnapshot.Modality.OCCURRED,
                    snapshot.proposition().operator().name(),
                    true,
                    snapshot.proposition().polarity() == CausalPropositionSnapshot.Polarity.DENIED
                            ? "DENIES"
                            : "SUPPORTS",
                    2));
            ids.put(claimRef, snapshot.proposition().materialFingerprint());
        }
        var input = new AnalysisBatchInput(
                analysisId,
                ModelRoute.STANDARD,
                List.of(source, target),
                evidence,
                List.of(new AnalysisBatchInput.InputGroup(
                        "g1",
                        "v2",
                        0,
                        1,
                        List.of(new AnalysisBatchInput.InputPair(
                                "c1",
                                "v1",
                                1,
                                timing.relation().name(),
                                timing.plausibility().name())))),
                false,
                Map.of(),
                Map.of("open:" + paidWorkKey, AnalysisBatchInput.DispatchChannel.OPEN_ENDPOINT));
        return new Prepared(input, Map.copyOf(ids));
    }

    private static AnalysisBatchInput.CatalogEvent event(String ref, CausalEndpointSnapshot endpoint) {
        var entities = new ArrayList<AnalysisBatchInput.EntityRef>();
        for (var participant : endpoint.participants()) {
            entities.add(new AnalysisBatchInput.EntityRef("n" + (entities.size() + 1), participant.rawRole()));
        }
        return new AnalysisBatchInput.CatalogEvent(
                ref, endpoint.rawPredicate(), PairAdmission.endpointTime(endpoint), entities);
    }

    private static void addEvidence(
            List<AnalysisBatchInput.CatalogEvidence> result,
            Map<String, String> ids,
            String eventRef,
            CausalEndpointSnapshot endpoint,
            String prefix,
            int limit) {
        for (var item : endpoint.evidence().stream().limit(limit).toList()) {
            var ref = "e" + (result.size() + 1);
            result.add(
                    new AnalysisBatchInput.CatalogEvidence(ref, eventRef, prefix, Instant.EPOCH, "und", item.quote()));
            ids.put(ref, item.provenanceFingerprint());
        }
    }

    private CausalAssessment validate(AnalysisBatchOutput output, Map<String, String> evidenceIds) {
        if (output.groups().size() != 1
                || !"g1".equals(output.groups().getFirst().groupRef())
                || output.groups().getFirst().pairs().size() != 1
                || !"c1".equals(output.groups().getFirst().pairs().getFirst().candidateRef())) {
            throw new IllegalArgumentException("open assessment response does not match requested hypothesis");
        }
        var assessment = output.groups().getFirst().pairs().getFirst().assessment();
        var violations = assessment.violations(
                Set.copyOf(evidenceIds.keySet()),
                new CausalAssessment.Limits(
                        settings.maxMechanismSteps(), settings.maxAlternativeCauses(), settings.maxTextChars()));
        if (!violations.isEmpty()) throw new IllegalArgumentException("open assessment semantic contract failed");
        return assessment;
    }

    private static String errorCode(RuntimeException failure) {
        var name = failure.getClass()
                .getSimpleName()
                .replaceAll("[^A-Za-z0-9_]", "_")
                .toUpperCase();
        return (name.isEmpty() ? "OPEN_ANALYSIS_FAILED" : name).substring(0, Math.min(64, name.length()));
    }

    private record Prepared(AnalysisBatchInput input, Map<String, String> evidenceIds) {}
}
