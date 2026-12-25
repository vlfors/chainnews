package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.BenchmarkDispatchFence;
import dev.vlfors.chainnews.causality.internal.application.port.AnalysisTokenEstimator;
import dev.vlfors.chainnews.causality.internal.application.port.AnalysisBatchCapacity;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisContextProvider;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAssessmentPublisher;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTransactions;
import dev.vlfors.chainnews.causality.internal.domain.AnalysisResult;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;
import dev.vlfors.chainnews.causality.internal.domain.EventFacts;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceSet;
import dev.vlfors.chainnews.causality.internal.domain.GroupResult;
import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * One planning cycle: claim ready groups, load exact context, finish deterministic and cached
 * pairs without LLM, assemble one bounded batch, call the analyzer once, validate per pair and
 * commit results, re-drives and outbox atomically with per-pair fencing.
 */
public final class AnalyzeCausalBatch {
    public enum Outcome {
        WAITING_FOR_HISTORY,
        IDLE,
        COMPLETED_WITHOUT_LLM,
        BATCH_COMPLETED,
        BATCH_FAILED,
        BUDGET_BLOCKED
    }

    private static final String DETERMINISTIC_ANALYZER = "deterministic-gate-v1";
    private static final int PRIORITY_LOOKAHEAD_MULTIPLIER = 4;
    private static final int MAX_BATCH_RETRY_EXPONENT = 10;

    private final AnalysisSettings settings;
    private final CausalAnalysisStore store;
    private final CausalAnalysisContextProvider contextProvider;
    private final RelationAnalyzer<AnalysisBatchInput, AnalysisBatchOutput> analyzer;
    private final AnalysisTokenEstimator estimator;
    private final CausalAssessmentPublisher publisher;
    private final CausalityTransactions transactions;
    private final CausalityClock clock;
    private final CausalityTelemetry telemetry;
    private final GroupPlanner planner;
    private final BatchAssembler assembler;
    private final BatchResultValidator validator;
    private final AnalysisQualityGate qualityGate;
    private final AnalysisBatchCapacity batchCapacity;

    public AnalyzeCausalBatch(
            AnalysisSettings settings,
            CausalAnalysisStore store,
            CausalAnalysisContextProvider contextProvider,
            RelationAnalyzer<AnalysisBatchInput, AnalysisBatchOutput> analyzer,
            AnalysisTokenEstimator estimator,
            CausalAssessmentPublisher publisher,
            CausalityTransactions transactions,
            CausalityClock clock,
            CausalityTelemetry telemetry,
            GroupPlanner planner,
            BatchAssembler assembler) {
        this(
                settings,
                store,
                contextProvider,
                analyzer,
                estimator,
                publisher,
                transactions,
                clock,
                telemetry,
                planner,
                assembler,
                AnalysisBatchCapacity.unlimited());
    }

    public AnalyzeCausalBatch(
            AnalysisSettings settings,
            CausalAnalysisStore store,
            CausalAnalysisContextProvider contextProvider,
            RelationAnalyzer<AnalysisBatchInput, AnalysisBatchOutput> analyzer,
            AnalysisTokenEstimator estimator,
            CausalAssessmentPublisher publisher,
            CausalityTransactions transactions,
            CausalityClock clock,
            CausalityTelemetry telemetry,
            GroupPlanner planner,
            BatchAssembler assembler,
            AnalysisBatchCapacity batchCapacity) {
        this.settings = Objects.requireNonNull(settings);
        this.store = Objects.requireNonNull(store);
        this.contextProvider = Objects.requireNonNull(contextProvider);
        this.analyzer = Objects.requireNonNull(analyzer);
        this.estimator = Objects.requireNonNull(estimator);
        this.publisher = Objects.requireNonNull(publisher);
        this.transactions = Objects.requireNonNull(transactions);
        this.clock = Objects.requireNonNull(clock);
        this.telemetry = Objects.requireNonNull(telemetry);
        this.planner = Objects.requireNonNull(planner);
        this.assembler = Objects.requireNonNull(assembler);
        this.batchCapacity = Objects.requireNonNull(batchCapacity);
        this.validator = new BatchResultValidator(settings);
        this.qualityGate = new AnalysisQualityGate(settings);
    }

    public Outcome runOnce() {
        if (!contextProvider.historyReady()) return Outcome.WAITING_FOR_HISTORY;
        var startedAt = clock.now();
        var claimed = transactions.inTransaction(() -> store.claimReady(
                priorityLookahead(settings.planningWindow()),
                settings.maxTargetsPerBatch(),
                settings.onlineMaxBatchWait(),
                settings.backfillMaxBatchWait(),
                settings.lease(),
                startedAt));
        if (claimed.isEmpty()) return Outcome.IDLE;
        var directDossiers = claimed.stream()
                .flatMap(group -> GroupPlanner.dossierRequests(group).stream())
                .distinct()
                .toList();
        // A multi-step path is a run-level result audit, not per-pair online context. Loading the evidence graph
        // here made every claimed pair repeat the same traversal and could starve the actual pair analysis.
        var dossier = contextProvider.loadDossiers(directDossiers);
        var contexts = dossier.contexts();
        contexts.values()
                .forEach(context -> telemetry.contextOutcome(context.status().name()));
        var relationClaims = dossier.claims();
        var openOwners = store.openOwnedPairs(directDossiers.stream()
                .map(request -> new CausalAnalysisContextProvider.Pair(
                        request.source().eventId(), request.target().eventId()))
                .toList());

        var builders = new LinkedHashMap<UUID, Builder>();
        var llmChunks = new ArrayList<PlannedGroup>();
        for (var claim : claimed) {
            var plan = planner.plan(claim, contexts, relationClaims, List.of(), openOwners);
            var builder = new Builder(plan);
            builders.put(claim.group().groupId(), builder);
            plan.gated().forEach(gated -> {
                telemetry.gatedPair(gated.reason());
                telemetry.temporalOutcome(gated.temporal().relation().name());
                builder.results.add(deterministicResult(plan, gated, startedAt));
            });
            for (var chunk : plan.chunks()) {
                chunk.pairs()
                        .forEach(pair -> telemetry.temporalOutcome(
                                pair.temporal().relation().name()));
                var cached = store.cachedResults(chunk.groupInputFingerprint());
                if (chunk.pairs().stream().allMatch(pair -> cached.containsKey(cacheKey(pair)))) {
                    telemetry.groupCacheHit();
                    chunk.pairs()
                            .forEach(
                                    pair -> builder.results.add(reused(plan, chunk, pair, cached.get(cacheKey(pair)))));
                } else if (settings.pairAnalysisReuseEnabled()) {
                    var remaining = new ArrayList<PlannedGroup.PlannedPair>();
                    for (var pair : chunk.pairs()) {
                        var previous =
                                store.latestPairAnalysis(pair.pair().candidateId(), pairFingerprint(chunk, pair));
                        if (previous.isPresent()) {
                            telemetry.pairAnalysisReused();
                            builder.results.add(reused(plan, chunk, pair, previous.orElseThrow()));
                        } else {
                            remaining.add(pair);
                        }
                    }
                    if (!remaining.isEmpty()) llmChunks.add(chunk.withPairs(remaining));
                } else {
                    llmChunks.add(chunk);
                }
            }
        }
        if (llmChunks.isEmpty()) {
            commit(null, null, "NO_LLM", List.copyOf(builders.values()), List.of(), null);
            return Outcome.COMPLETED_WITHOUT_LLM;
        }

        var initialAssembly = assembler.assemble(llmChunks);
        var capacity = batchCapacity.select(initialAssembly.selected().stream()
                .map(chunk ->
                        new AnalysisBatchCapacity.Chunk(chunk.chunk().key(), PreparedBatch.dispatchPairWork(chunk)))
                .toList());
        var plannedKeys = initialAssembly.selected().stream()
                .map(chunk -> chunk.chunk().key())
                .collect(Collectors.toSet());
        var decidedKeys = new HashSet<>(capacity.admittedChunkKeys());
        decidedKeys.addAll(capacity.deferredReasons().keySet());
        if (!plannedKeys.equals(decidedKeys)
                || !Collections.disjoint(
                        capacity.admittedChunkKeys(), capacity.deferredReasons().keySet())) {
            throw new IllegalStateException("analysis capacity must decide every chunk exactly once");
        }
        transactions.run(() -> initialAssembly.selected().stream()
                .filter(chunk ->
                        capacity.deferredReasons().containsKey(chunk.chunk().key()))
                .forEach(chunk -> store.budgetBlock(
                        chunk.chunk().group().groupId(),
                        chunk.pairs().stream()
                                .map(pair -> pair.pair().candidateId())
                                .collect(Collectors.toSet()),
                        capacity.deferredReasons().get(chunk.chunk().key()))));
        var capacitySelected = initialAssembly.selected().stream()
                .filter(chunk ->
                        capacity.admittedChunkKeys().contains(chunk.chunk().key()))
                .toList();
        if (capacitySelected.isEmpty()) {
            commit(null, null, "NO_LLM", List.copyOf(builders.values()), List.of(), null);
            return Outcome.BUDGET_BLOCKED;
        }
        // Recompute token estimates for the admitted whole chunks; their contents and fingerprints stay unchanged.
        var assembly = assembler.assemble(capacitySelected);
        var inBatch = new HashSet<UUID>();
        assembly.selected().forEach(chunk -> inBatch.add(chunk.chunk().group().groupId()));
        var outside = builders.values().stream()
                .filter(builder -> !inBatch.contains(builder.groupId()))
                .toList();
        commit(null, null, "NO_LLM", outside, List.of(), null);
        var batchBuilders = builders.values().stream()
                .filter(builder -> inBatch.contains(builder.groupId()))
                .toList();

        var route = assembly.selected().getFirst().route();
        var prepared = PreparedBatch.prepare(
                UUID.randomUUID(),
                route,
                assembly.selected(),
                settings.crossGroupObservationsEnabled(),
                analyzer.descriptor().canonical(),
                estimator.version(),
                assembly.estimatedInputTokens(),
                assembly.estimatedOutputTokens());
        transactions.run(() -> store.saveBatch(prepared, clock.now()));
        recordBatchShape(prepared);

        AnalysisBatchOutput output;
        try {
            output = analyzer.analyze(prepared.input());
        } catch (PaidBudgetBlockedException blocked) {
            transactions.run(() -> prepared.groups()
                    .forEach(chunk -> store.budgetBlock(
                            chunk.chunk().group().groupId(),
                            chunk.pairs().stream()
                                    .map(pair -> pair.pair().candidateId())
                                    .collect(Collectors.toSet()),
                            blocked.reason())));
            return Outcome.BUDGET_BLOCKED;
        } catch (ProviderCallException failure) {
            var failureCode = ProviderFailureCode.classify(failure);
            telemetry.providerCall(route.name(), "FAILED", 0, null, null, null);
            failBatch(prepared, batchBuilders, BatchAttempt.Status.PROVIDER_FAILED, null, failureCode);
            return Outcome.BATCH_FAILED;
        } catch (InvalidBatchEnvelopeException invalid) {
            invalid.errors().forEach(telemetry::validationFailure);
            failBatch(
                    prepared, batchBuilders, BatchAttempt.Status.INVALID_ENVELOPE, invalid.call(), "INVALID_ENVELOPE");
            return Outcome.BATCH_FAILED;
        }
        if (!contextProvider.dossiersCurrent(dossier.versions().values())) {
            telemetry.validationFailure("STALE_DOSSIER");
            failBatch(
                    prepared,
                    withoutResults(batchBuilders),
                    BatchAttempt.Status.PARTIAL,
                    output.call(),
                    "STALE_DOSSIER");
            return Outcome.BATCH_FAILED;
        }
        var call = output.call();
        telemetry.providerCall(
                route.name(),
                "SUCCEEDED",
                call.latencyMillis(),
                call.inputTokens(),
                call.outputTokens(),
                call.cachedInputTokens());
        var report = validator.validate(prepared, output);
        if (!report.envelopeValid()) {
            report.envelopeErrors().forEach(telemetry::validationFailure);
            failBatch(prepared, batchBuilders, BatchAttempt.Status.INVALID_ENVELOPE, call, "INVALID_ENVELOPE");
            return Outcome.BATCH_FAILED;
        }

        var escalated = false;
        var partial = false;
        for (var chunk : prepared.groups()) {
            var builder = builders.get(chunk.chunk().group().groupId());
            var validation = report.groups().get(chunk.chunk().key());
            validation.invalid().values().forEach(codes -> codes.forEach(telemetry::validationFailure));
            var codes =
                    qualityGate.evaluate(validation.valid().values(), call.repaired(), chunk.unusedNextTierEvidence());
            codes.forEach(telemetry::qualityOutcome);
            if (chunk.route() == ModelRoute.STANDARD
                    && settings.premiumEscalationEnabled()
                    && codes.stream().anyMatch(code -> !"SCHEMA_REPAIRED".equals(code))) {
                escalated = true;
                for (var pair : chunk.pairs()) {
                    var candidateId = pair.pair().candidateId();
                    var hints = new ArrayList<>(codes);
                    hints.addAll(validation.invalid().getOrDefault(candidateId, List.of()));
                    builder.redrive.put(
                            candidateId,
                            new BatchCommit.Redrive(
                                    ModelRoute.PREMIUM,
                                    validation.invalid().containsKey(candidateId),
                                    hints.stream().distinct().sorted().toList(),
                                    validation.valid().get(candidateId)));
                }
                continue;
            }
            for (var pair : chunk.pairs()) {
                var candidateId = pair.pair().candidateId();
                var assessment = validation.valid().get(candidateId);
                if (assessment != null) {
                    var quality = qualityGate
                                    .evaluate(List.of(assessment), false, chunk.unusedNextTierEvidence())
                                    .isEmpty()
                            ? AnalysisResult.QualityStatus.PASSED
                            : AnalysisResult.QualityStatus.DEGRADED;
                    builder.results.add(
                            llmResult(builder.plan, chunk, pair, assessment, quality, prepared, call, startedAt));
                } else {
                    partial = true;
                    builder.redrive.put(
                            candidateId,
                            new BatchCommit.Redrive(
                                    chunk.route(), true, validation.invalid().get(candidateId), null));
                }
            }
            if (validation.groupResult() != null && builder.groupResult == null)
                builder.groupResult = validation.groupResult();
            builder.cacheKeys.add(chunk.groupInputFingerprint());
        }
        var status = escalated
                ? BatchAttempt.Status.ESCALATED
                : partial ? BatchAttempt.Status.PARTIAL : BatchAttempt.Status.SUCCEEDED;
        var committed = commit(
                prepared,
                status,
                status == BatchAttempt.Status.SUCCEEDED ? "COMPLETED" : "PARTIAL",
                batchBuilders,
                List.of(new BatchAttempt(
                        UUID.randomUUID(), prepared.batchId(), route, status, call, null, clock.now())),
                call,
                dossier.versions().values());
        if (!committed) {
            telemetry.validationFailure("STALE_DOSSIER");
            failBatch(prepared, withoutResults(batchBuilders), BatchAttempt.Status.PARTIAL, call, "STALE_DOSSIER");
            return Outcome.BATCH_FAILED;
        }
        // A schema-invalid pair that exhausted its bounded redrives will never emit an analysis result and
        // therefore cannot reach RegisterModelReviewRequest, which normally returns unused Terra/Sol capacity.
        // Release that benchmark-only reserve here after the terminal transition has committed.
        batchBuilders.stream()
                .flatMap(builder -> builder.redrive.entrySet().stream()
                        .filter(entry -> entry.getValue().countsAgainstLimit())
                        .filter(entry -> builder.plan
                                                .claimed()
                                                .pendingPairs()
                                                .get(entry.getKey())
                                                .redriveCount()
                                        + 1
                                > settings.pairRedriveAttempts())
                        .map(Map.Entry::getKey))
                .distinct()
                .forEach(AnalyzeCausalBatch::releaseReviewReservation);
        return Outcome.BATCH_COMPLETED;
    }

    static int priorityLookahead(int planningWindow) {
        return (int) Math.min(Integer.MAX_VALUE, (long) planningWindow * PRIORITY_LOOKAHEAD_MULTIPLIER);
    }

    private static List<Builder> withoutResults(List<Builder> builders) {
        return builders.stream().map(builder -> new Builder(builder.plan)).toList();
    }

    private void failBatch(
            PreparedBatch prepared,
            List<Builder> builders,
            BatchAttempt.Status status,
            ProviderCall call,
            String code) {
        var finalAttempt = new HashSet<UUID>();
        for (var builder : builders) {
            if (builder.plan.claimed().attempts() + 1 < settings.providerMaxAttempts()) continue;
            finalAttempt.add(builder.groupId());
            // A premium route that cannot answer may materialize the valid standard draft as DEGRADED.
            if (!"STALE_DOSSIER".equals(code)
                    && prepared.route() == ModelRoute.PREMIUM
                    && settings.publishDegradedStandardOnPremiumFailure()) {
                for (var chunk : prepared.groups()) {
                    if (!chunk.chunk().group().groupId().equals(builder.groupId())) continue;
                    for (var pair : chunk.pairs()) {
                        var draft = builder.plan
                                .claimed()
                                .pendingPairs()
                                .get(pair.pair().candidateId())
                                .standardDraft();
                        if (draft != null) {
                            builder.results.add(llmResult(
                                    builder.plan,
                                    chunk,
                                    pair,
                                    draft,
                                    AnalysisResult.QualityStatus.DEGRADED,
                                    prepared,
                                    null,
                                    clock.now()));
                        }
                    }
                }
            }
        }
        var attempt = new BatchAttempt(
                UUID.randomUUID(), prepared.batchId(), prepared.route(), status, call, code, clock.now());
        commit(prepared, status, "FAILED", builders, List.of(attempt), call);
        var now = clock.now();
        transactions.run(() -> builders.forEach(builder -> {
            var attempts = builder.plan.claimed().attempts();
            var delay = settings.retryBaseDelay().multipliedBy(1L << Math.min(attempts, MAX_BATCH_RETRY_EXPONENT));
            store.release(builder.groupId(), now.plus(delay), code, true, settings.providerMaxAttempts());
        }));
        // Terminal provider/group failures have no downstream Luna result that could release the reserve.
        prepared.groups().stream()
                .filter(group -> finalAttempt.contains(group.chunk().group().groupId()))
                .flatMap(group -> group.pairs().stream())
                .map(pair -> pair.pair().candidateId())
                .distinct()
                .forEach(AnalyzeCausalBatch::releaseReviewReservation);
        telemetry.batch(
                prepared.route().name(),
                "FAILED",
                prepared.groups().size(),
                prepared.pairCount(),
                prepared.input().events().size(),
                prepared.input().evidence().size(),
                prepared.estimatedInputTokens(),
                0);
        if (!finalAttempt.isEmpty()) telemetry.qualityOutcome("PROVIDER_TERMINAL");
    }

    private static void releaseReviewReservation(UUID candidateId) {
        BenchmarkDispatchFence.releaseReviewReservation("candidate:" + candidateId);
    }

    private void commit(
            PreparedBatch prepared,
            BatchAttempt.Status status,
            String executionStatus,
            List<Builder> builders,
            List<BatchAttempt> attempts,
            ProviderCall call) {
        commit(prepared, status, executionStatus, builders, attempts, call, List.of());
    }

    private boolean commit(
            PreparedBatch prepared,
            BatchAttempt.Status status,
            String executionStatus,
            List<Builder> builders,
            List<BatchAttempt> attempts,
            ProviderCall call,
            Collection<CausalAnalysisContextProvider.DossierVersion> expectedDossiers) {
        if (builders.isEmpty() && attempts.isEmpty()) return true;
        var groups = builders.stream().map(Builder::toCommit).toList();
        var batchId = prepared == null ? null : prepared.batchId();
        return transactions.inTransaction(() -> {
            if (!expectedDossiers.isEmpty() && !contextProvider.lockDossiersCurrent(expectedDossiers)) return false;
            attempts.forEach(store::recordAttempt);
            var published = store.commit(
                    new BatchCommit(batchId, executionStatus, settings.pairRedriveAttempts(), groups), clock.now());
            published.forEach(result -> {
                publisher.completed(result);
                telemetry.conclusion(
                        result.analysisVersion(),
                        String.valueOf(result.analyzer().route()),
                        result.assessment().conclusion().name());
            });
            var totalResults =
                    groups.stream().mapToInt(group -> group.results().size()).sum();
            var staleBeforeCommit = totalResults - published.size();
            for (int index = 0; index < staleBeforeCommit; index++) telemetry.staleBeforeCommit();
            if (prepared != null) {
                publisher.batchCompleted(summary(prepared, groups, executionStatus));
            }
            return true;
        });
    }

    private BatchSummary summary(PreparedBatch prepared, List<BatchCommit.GroupCommit> groups, String status) {
        int completed = 0, skipped = 0, stale = 0, invalid = 0, failed = 0;
        for (var group : groups) {
            for (var result : group.results()) {
                if (result.batchId() != null && result.batchId().equals(prepared.batchId())) completed++;
                else skipped++;
            }
            stale += group.stale().size();
            invalid += (int) group.redrive().values().stream()
                    .filter(BatchCommit.Redrive::countsAgainstLimit)
                    .count();
            failed += group.failed().size();
        }
        var descriptor = analyzer.descriptor();
        return new BatchSummary(
                prepared.batchId(),
                prepared.batchFingerprint(),
                prepared.route(),
                descriptor.canonical() + "|" + estimator.version(),
                prepared.groups().size(),
                prepared.pairCount(),
                completed,
                skipped,
                stale,
                invalid,
                failed,
                status,
                prepared.groups().getFirst().chunk().group().correlationId());
    }

    private void recordBatchShape(PreparedBatch prepared) {
        var catalogEvidence = prepared.input().evidence().size();
        var referenced = prepared.groups().stream()
                .mapToLong(group -> group.targetSelected().size()
                        + group.pairs().stream()
                                .mapToLong(pair -> pair.sourceSelected().size()
                                        + pair.mechanisms().stream()
                                                .mapToLong(path ->
                                                        path.selectedEvidence().size())
                                                .sum())
                                .sum())
                .sum();
        var dedup = referenced == 0 ? 0.0 : 1.0 - (double) catalogEvidence / referenced;
        telemetry.batch(
                prepared.route().name(),
                "ASSEMBLED",
                prepared.groups().size(),
                prepared.pairCount(),
                prepared.input().events().size(),
                catalogEvidence,
                prepared.estimatedInputTokens(),
                dedup);
    }

    private AnalysisResult llmResult(
            GroupPlanner.Plan plan,
            PlannedGroup chunk,
            PlannedGroup.PlannedPair pair,
            CausalAssessment assessment,
            AnalysisResult.QualityStatus quality,
            PreparedBatch prepared,
            ProviderCall call,
            Instant startedAt) {
        var group = plan.claimed().group();
        var descriptor = analyzer.descriptor();
        return new AnalysisResult(
                UUID.randomUUID(),
                prepared.batchId(),
                group.groupId(),
                pair.pair().candidateId(),
                pair.pair().lifecycleVersion(),
                pair.pair().evaluationFingerprint(),
                group.runId(),
                group.targetGeneration(),
                pair.pair().sourceEventId(),
                group.targetEventId(),
                versions(pair.sourceFacts(), pair.sourceEvidence()),
                versions(chunk.targetFacts(), chunk.targetEvidence()),
                settings.analysisVersion(),
                settings.temporalPolicyVersion(),
                chunk.groupInputFingerprint(),
                pair.inputFingerprint(),
                chunk.contextFingerprint(),
                prepared.batchFingerprint(),
                pair.temporal(),
                assessment,
                quality,
                new AnalysisResult.AnalyzerMetadata(
                        descriptor.version(),
                        descriptor.parameters().get("promptVersion"),
                        descriptor.parameters().get("schemaVersion"),
                        chunk.route().name(),
                        call == null ? null : call.provider(),
                        call == null ? null : call.model()),
                null,
                startedAt,
                clock.now(),
                group.correlationId(),
                group.causationId(),
                AnalysisResult.CONTRACT_VERSION,
                hypothesisOf(plan, pair.pair().candidateId()),
                pair.sourceFacts(),
                chunk.targetFacts(),
                groupCatalog(chunk),
                retrievedMechanisms(pair));
    }

    private static UUID hypothesisOf(GroupPlanner.Plan plan, UUID candidateId) {
        return plan.claimed().pendingPairs().get(candidateId).hypothesisId();
    }

    /** Exact evidence items the result was produced from, target first; no duplicates. */
    private static List<EvidenceItem> catalog(List<EvidenceItem> target, List<EvidenceItem> source) {
        var items = new LinkedHashMap<String, EvidenceItem>();
        target.forEach(item -> items.putIfAbsent(item.eventId() + ":" + item.evidenceId(), item));
        source.forEach(item -> items.putIfAbsent(item.eventId() + ":" + item.evidenceId(), item));
        return List.copyOf(items.values());
    }

    /** Exact bounded group catalog, including evidence for alternative source Events shown to the model. */
    private static List<EvidenceItem> groupCatalog(PlannedGroup chunk) {
        var items = new LinkedHashMap<String, EvidenceItem>();
        chunk.targetSelected().forEach(item -> items.putIfAbsent(item.eventId() + ":" + item.evidenceId(), item));
        chunk.pairs().forEach(pair -> {
            pair.sourceSelected().forEach(item -> items.putIfAbsent(item.eventId() + ":" + item.evidenceId(), item));
            pair.mechanisms()
                    .forEach(path -> path.selectedEvidence()
                            .forEach(item -> items.putIfAbsent(item.eventId() + ":" + item.evidenceId(), item)));
        });
        return List.copyOf(items.values());
    }

    private AnalysisResult deterministicResult(
            GroupPlanner.Plan plan, GroupPlanner.GatedPair gated, Instant startedAt) {
        var group = plan.claimed().group();
        var target = plan.context().target();
        var planned = gated.planned();
        var groupInput = CausalFingerprint.sha256(String.join(
                "|",
                PairAdmission.VERSION,
                group.targetEventId().toString(),
                group.selectedSetFingerprint(),
                gated.reason(),
                target.facts().factsFingerprint(),
                target.evidence().evidenceSetFingerprint(),
                planned.sourceFacts().factsFingerprint(),
                planned.sourceEvidence().evidenceSetFingerprint(),
                settings.groupPolicyCanonical()));
        var context =
                CausalFingerprint.sha256("gated-context-v1|" + target.evidence().evidenceSetFingerprint() + "|"
                        + planned.sourceEvidence().evidenceSetFingerprint());
        return new AnalysisResult(
                UUID.randomUUID(),
                null,
                group.groupId(),
                gated.pair().candidateId(),
                gated.pair().lifecycleVersion(),
                gated.pair().evaluationFingerprint(),
                group.runId(),
                group.targetGeneration(),
                gated.pair().sourceEventId(),
                group.targetEventId(),
                versions(planned.sourceFacts(), planned.sourceEvidence()),
                versions(target.facts(), target.evidence()),
                settings.analysisVersion(),
                settings.temporalPolicyVersion(),
                groupInput,
                GroupPlanner.inputFingerprint(groupInput, planned),
                context,
                null,
                gated.temporal(),
                gated.assessment(),
                AnalysisResult.QualityStatus.DETERMINISTIC,
                new AnalysisResult.AnalyzerMetadata(DETERMINISTIC_ANALYZER, null, null, null, null, null),
                null,
                startedAt,
                clock.now(),
                group.correlationId(),
                group.causationId(),
                AnalysisResult.CONTRACT_VERSION,
                hypothesisOf(plan, gated.pair().candidateId()),
                planned.sourceFacts(),
                target.facts(),
                catalog(target.evidence().items(), planned.sourceEvidence().items()),
                List.of());
    }

    private AnalysisResult reused(
            GroupPlanner.Plan plan, PlannedGroup chunk, PlannedGroup.PlannedPair pair, AnalysisResult cached) {
        var group = plan.claimed().group();
        return new AnalysisResult(
                UUID.randomUUID(),
                cached.batchId(),
                group.groupId(),
                pair.pair().candidateId(),
                pair.pair().lifecycleVersion(),
                pair.pair().evaluationFingerprint(),
                group.runId(),
                group.targetGeneration(),
                pair.pair().sourceEventId(),
                group.targetEventId(),
                cached.source(),
                cached.target(),
                cached.analysisVersion(),
                cached.temporalPolicyVersion(),
                chunk.groupInputFingerprint(),
                cached.inputFingerprint(),
                cached.contextFingerprint(),
                cached.batchFingerprint(),
                cached.temporal(),
                cached.assessment(),
                cached.qualityStatus(),
                cached.analyzer(),
                cached.analysisId(),
                cached.startedAt(),
                clock.now(),
                group.correlationId(),
                group.causationId(),
                AnalysisResult.CONTRACT_VERSION,
                hypothesisOf(plan, pair.pair().candidateId()),
                cached.sourceFacts(),
                cached.targetFacts(),
                cached.evidenceCatalog(),
                cached.retrievedMechanisms());
    }

    private static List<AnalysisResult.RetrievedMechanism> retrievedMechanisms(PlannedGroup.PlannedPair pair) {
        return pair.mechanisms().stream()
                .map(path -> new AnalysisResult.RetrievedMechanism(
                        path.intermediates().stream()
                                .map(intermediate -> intermediate.facts().eventId())
                                .toList(),
                        path.selectedEvidence().stream()
                                .map(EvidenceItem::evidenceId)
                                .distinct()
                                .toList(),
                        path.retrievalRank()))
                .toList();
    }

    private static AnalysisResult.EventVersions versions(EventFacts facts, EvidenceSet evidence) {
        return new AnalysisResult.EventVersions(
                facts.factsVersion(),
                evidence.requestedMembershipVersion(),
                evidence.membershipVersion(),
                evidence.evidenceSetFingerprint(),
                evidence.baseline());
    }

    /** REL-63: the pair fingerprint the analysis of this pair would get (see {@code AnalysisResult#pairFingerprint}). */
    private String pairFingerprint(PlannedGroup chunk, PlannedGroup.PlannedPair pair) {
        var descriptor = analyzer.descriptor();
        return PairAnalysisKeyV2.of(
                pair.pair().evaluationFingerprint(),
                pair.sourceFacts().factsFingerprint(),
                chunk.targetFacts().factsFingerprint(),
                pair.temporal().canonical(),
                groupCatalog(chunk),
                settings.analysisVersion(),
                descriptor.version(),
                descriptor.parameters().get("promptVersion"),
                descriptor.parameters().get("schemaVersion"),
                settings.groupPolicyCanonical());
    }

    public static String cacheKey(PlannedGroup.PlannedPair pair) {
        return pair.pair().sourceEventId() + "|" + pair.pair().evaluationFingerprint();
    }

    /** Mutable accumulation of one group's outcome within a cycle. */
    private static final class Builder {
        private final GroupPlanner.Plan plan;
        private final List<AnalysisResult> results = new ArrayList<>();
        private final Map<UUID, BatchCommit.Redrive> redrive = new HashMap<>();
        private final List<String> cacheKeys = new ArrayList<>();
        private GroupResult groupResult;

        private Builder(GroupPlanner.Plan plan) {
            this.plan = plan;
        }

        private UUID groupId() {
            return plan.claimed().group().groupId();
        }

        private BatchCommit.GroupCommit toCommit() {
            var group = plan.claimed().group();
            return new BatchCommit.GroupCommit(
                    group.groupId(),
                    group.targetEventId(),
                    group.targetGeneration(),
                    results,
                    plan.stale(),
                    plan.failed(),
                    redrive,
                    groupResult,
                    cacheKeys.isEmpty() ? null : cacheKeys.getFirst(),
                    plan.groupError());
        }
    }
}
