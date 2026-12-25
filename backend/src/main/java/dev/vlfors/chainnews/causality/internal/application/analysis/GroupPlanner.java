package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisContextProvider;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisStore;
import dev.vlfors.chainnews.causality.internal.application.temporal.TemporalRelationAnalyzer;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceSet;
import dev.vlfors.chainnews.causality.internal.domain.GroupPair;
import dev.vlfors.chainnews.causality.internal.domain.TargetGroupChunk;
import dev.vlfors.chainnews.causality.internal.domain.TemporalAssessment;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Turns a claimed group and its exact context into deterministic outcomes (stale, failed and
 * pre-model deferral) and LLM-ready chunks. The group input
 * fingerprint is computed from the STANDARD evidence tier and excludes candidate, lifecycle,
 * run, generation and route identity, so it is stable across neighbours, runs and escalation.
 */
public final class GroupPlanner {
    private static final int MAX_MECHANISM_CANDIDATES_PER_PAIR = 8;

    private final AnalysisSettings settings;
    private final TemporalRelationAnalyzer temporal;
    private final BatchAssembler assembler;
    private final String analyzerCanonical;

    public GroupPlanner(
            AnalysisSettings settings,
            TemporalRelationAnalyzer temporal,
            BatchAssembler assembler,
            String analyzerCanonical) {
        this.settings = settings;
        this.temporal = temporal;
        this.assembler = assembler;
        this.analyzerCanonical = analyzerCanonical;
    }

    /** Deterministic pair outcome decided before any LLM call. */
    public record GatedPair(
            GroupPair pair,
            TemporalAssessment temporal,
            CausalAssessment assessment,
            PlannedGroup.PlannedPair planned,
            String reason) {}

    public record Plan(
            ClaimedGroup claimed,
            String groupError,
            Map<UUID, String> stale,
            Map<UUID, String> failed,
            List<GatedPair> gated,
            List<PlannedGroup> chunks,
            PlannedContext context) {}

    /** Exact target context shared by deterministic results of the group. */
    public record PlannedContext(EventContext target) {}

    /**
     * Context of every pair of the group, not only the pending ones: chunk boundaries and group
     * fingerprints are derived from the whole selected set, so a re-drive or a later chunk keeps
     * the identity the group had when all of its pairs were pending.
     */
    public static List<EventVersionKey> keys(ClaimedGroup claimed) {
        var group = claimed.group();
        var keys = new ArrayList<EventVersionKey>();
        keys.add(new EventVersionKey(
                group.targetEventId(), group.targetFactsVersion(), group.targetMembershipVersion()));
        group.pairs()
                .forEach(pair -> keys.add(new EventVersionKey(
                        pair.sourceEventId(), pair.sourceFactsVersion(), pair.sourceMembershipVersion())));
        return keys;
    }

    public Plan plan(ClaimedGroup claimed, Map<EventVersionKey, EventContext> contexts) {
        return plan(claimed, contexts, Map.of());
    }

    /** Pairs of the group whose article relation claims {@link #plan} needs. */
    public static List<CausalAnalysisContextProvider.Pair> claimPairs(ClaimedGroup claimed) {
        var group = claimed.group();
        return group.pairs().stream()
                .map(pair -> new CausalAnalysisContextProvider.Pair(pair.sourceEventId(), group.targetEventId()))
                .toList();
    }

    public static List<CausalAnalysisContextProvider.DossierRequest> dossierRequests(ClaimedGroup claimed) {
        var group = claimed.group();
        var target =
                new EventVersionKey(group.targetEventId(), group.targetFactsVersion(), group.targetMembershipVersion());
        return group.pairs().stream()
                .map(pair -> new CausalAnalysisContextProvider.DossierRequest(
                        new EventVersionKey(
                                pair.sourceEventId(), pair.sourceFactsVersion(), pair.sourceMembershipVersion()),
                        target))
                .toList();
    }

    /**
     * {@code claims} adds each pair's article relation claims ({@code RELATION_CLAIM} items) to its
     * source evidence. Without claims every fingerprint equals the one of a plan without them.
     */
    public Plan plan(
            ClaimedGroup claimed,
            Map<EventVersionKey, EventContext> contexts,
            Map<CausalAnalysisContextProvider.Pair, List<EvidenceItem>> claims) {
        return plan(claimed, contexts, claims, List.of());
    }

    /** Adds bounded, already-selected two-leg retrieval paths as review context, never as a verdict. */
    public Plan plan(
            ClaimedGroup claimed,
            Map<EventVersionKey, EventContext> contexts,
            Map<CausalAnalysisContextProvider.Pair, List<EvidenceItem>> claims,
            List<CausalAnalysisStore.MechanismBridge> bridges) {
        return plan(claimed, contexts, claims, bridges, Set.of());
    }

    public Plan plan(
            ClaimedGroup claimed,
            Map<EventVersionKey, EventContext> contexts,
            Map<CausalAnalysisContextProvider.Pair, List<EvidenceItem>> claims,
            List<CausalAnalysisStore.MechanismBridge> bridges,
            Set<CausalAnalysisContextProvider.Pair> openOwners) {
        var group = claimed.group();
        var target = contexts.get(new EventVersionKey(
                group.targetEventId(), group.targetFactsVersion(), group.targetMembershipVersion()));
        var stale = new LinkedHashMap<UUID, String>();
        var failed = new LinkedHashMap<UUID, String>();
        var pending = group.pairs().stream()
                .filter(pair -> claimed.pendingPairs().containsKey(pair.candidateId()))
                .toList();
        if (target == null || target.status() != EventContext.Status.FOUND) {
            var code = target != null && target.status() == EventContext.Status.STALE
                    ? "STALE_CONTEXT"
                    : "CONTEXT_HISTORY_MISSING";
            pending.forEach(pair -> (code.equals("STALE_CONTEXT") ? stale : failed).put(pair.candidateId(), code));
            return new Plan(claimed, code, stale, failed, List.of(), List.of(), new PlannedContext(target));
        }
        var gated = new ArrayList<GatedPair>();
        // LLM-eligible pairs of the whole selected set, in group pair order; pending ones are a subset.
        var llm = new ArrayList<PlannedGroup.PlannedPair>();
        for (var pair : group.pairs()) {
            var isPending = claimed.pendingPairs().containsKey(pair.candidateId());
            var directedPair = new CausalAnalysisContextProvider.Pair(pair.sourceEventId(), group.targetEventId());
            if (openOwners.contains(directedPair)) {
                if (isPending) stale.put(pair.candidateId(), "OPEN_FLOW_OWNS_PAIR");
                continue;
            }
            var source = contexts.get(new EventVersionKey(
                    pair.sourceEventId(), pair.sourceFactsVersion(), pair.sourceMembershipVersion()));
            if (source == null || source.status() == EventContext.Status.HISTORY_MISSING) {
                if (isPending) failed.put(pair.candidateId(), "CONTEXT_HISTORY_MISSING");
                continue;
            }
            if (source.status() == EventContext.Status.STALE) {
                if (isPending) stale.put(pair.candidateId(), "STALE_CONTEXT");
                continue;
            }
            var assessment =
                    temporal.assess(source.facts().time(), target.facts().time());
            var request = new CausalAnalysisStore.MechanismRequest(
                    new EventVersionKey(
                            pair.sourceEventId(), pair.sourceFactsVersion(), pair.sourceMembershipVersion()),
                    new EventVersionKey(
                            group.targetEventId(), group.targetFactsVersion(), group.targetMembershipVersion()));
            var mechanisms = bridges.stream()
                    .filter(path -> path.request().equals(request))
                    .map(path -> mechanism(path, contexts, claims))
                    .flatMap(Optional::stream)
                    .limit(MAX_MECHANISM_CANDIDATES_PER_PAIR)
                    .toList();
            var planned = new PlannedGroup.PlannedPair(
                    pair,
                    source.facts(),
                    source.evidence(),
                    List.of(),
                    assessment,
                    "",
                    claims.getOrDefault(directedPair, List.of()),
                    mechanisms);
            var signal = pair.impactExposure()
                    || !mechanisms.isEmpty()
                    || planned.claims().stream()
                            .anyMatch(item -> boundClaimForPair(item, pair.sourceEventId(), group.targetEventId()));
            var block = PairAdmission.block(
                    pair.sourceEventId(),
                    group.targetEventId(),
                    source.evidence().items().stream().anyMatch(GroupPlanner::grounded),
                    target.evidence().items().stream().anyMatch(GroupPlanner::grounded),
                    assessment.plausibility() == TemporalAssessment.Plausibility.INCOMPATIBLE,
                    signal);
            if (block == null) {
                llm.add(planned);
            } else if (isPending) {
                var deferred = block == PairAdmission.Block.TEMPORAL_INCOMPATIBLE
                        ? CausalAssessment.temporalIncompatible()
                        : CausalAssessment.admissionDeferred(block.name());
                gated.add(new GatedPair(pair, assessment, deferred, planned, block.name()));
            }
        }
        var pendingLlm = llm.stream()
                .filter(pair -> claimed.pendingPairs().containsKey(pair.pair().candidateId()))
                .toList();
        var chunks = new ArrayList<PlannedGroup>();
        if (!pendingLlm.isEmpty()) {
            var size = retryChunkSize(
                    Math.min(settings.maxPairsPerBatch(), settings.maxSourcesPerTarget()), claimed.attempts());
            while (true) {
                // The size must fit the whole chunks, so a re-drive of a subset keeps the same boundaries.
                if (chunk(claimed, target, llm, size, false).stream().allMatch(assembler::fitsAlone)) {
                    chunks.addAll(chunk(claimed, target, llm, size, true));
                    break;
                }
                if (size == 1) {
                    pendingLlm.forEach(pair -> failed.put(pair.pair().candidateId(), "TOKEN_BUDGET_EXCEEDED"));
                    break;
                }
                size = Math.max(1, size / 2);
            }
        }
        return new Plan(claimed, null, stale, failed, gated, chunks, new PlannedContext(target));
    }

    private static boolean grounded(EvidenceItem item) {
        return item.provenance() != null && item.provenance().complete();
    }

    private static boolean boundClaimForPair(EvidenceItem item, UUID source, UUID target) {
        var claim = item.claim();
        return grounded(item)
                && claim != null
                && claim.canonicalEvidence()
                && ("BOUND".equals(claim.bindingState()) || "LEGACY_BOUND".equals(claim.bindingState()))
                && source.equals(claim.causeEventId())
                && target.equals(claim.effectEventId());
    }

    /**
     * Chunk boundaries come from every LLM-eligible pair of the group; only chunks with pending
     * pairs are returned, and they carry just those pairs. Fingerprints, context and evidence
     * selection always describe the whole chunk.
     */
    private List<PlannedGroup> chunk(
            ClaimedGroup claimed,
            EventContext target,
            List<PlannedGroup.PlannedPair> llm,
            int size,
            boolean pendingOnly) {
        var slices = classSlices(llm, size, target.facts().eventId());
        var count = slices.size();
        var result = new ArrayList<PlannedGroup>(count);
        for (int index = 0; index < count; index++) {
            var slice = slices.get(index);
            if (pendingOnly && slice.stream().noneMatch(pair -> pending(claimed, pair))) continue;
            result.add(planChunk(claimed, target, index, count, slice, size, route(claimed, slice), pendingOnly));
        }
        return result;
    }

    /** Strong evidence never lends its priority to a weaker pair in the same paid chunk. */
    private static List<List<PlannedGroup.PlannedPair>> classSlices(
            List<PlannedGroup.PlannedPair> pairs, int size, UUID targetEventId) {
        var result = new ArrayList<List<PlannedGroup.PlannedPair>>();
        for (var evidenceClass : List.of(
                PlannedGroup.EvidenceClass.EXACT_RELATION_CLAIM,
                PlannedGroup.EvidenceClass.FULL_GROUNDED_PATH,
                PlannedGroup.EvidenceClass.PARTIAL_PATH,
                PlannedGroup.EvidenceClass.FACT_INFERENCE_PATH,
                PlannedGroup.EvidenceClass.SEARCH_HYPOTHESIS)) {
            var sameClass = pairs.stream()
                    .filter(pair -> PlannedGroup.evidenceClass(pair, targetEventId) == evidenceClass)
                    .toList();
            for (var start = 0; start < sameClass.size(); start += size) {
                result.add(sameClass.subList(start, Math.min(sameClass.size(), start + size)));
            }
        }
        return List.copyOf(result);
    }

    /** A provider failure is retried with progressively smaller payloads, down to one pair. */
    static int retryChunkSize(int configuredSize, int previousAttempts) {
        var size = configuredSize;
        for (var attempt = 0; attempt < previousAttempts && size > 1; attempt++) {
            size = Math.max(1, size / 2);
        }
        return size;
    }

    private static ModelRoute route(ClaimedGroup claimed, List<PlannedGroup.PlannedPair> slice) {
        return slice.stream()
                        .filter(pair -> pending(claimed, pair))
                        .anyMatch(pair -> work(claimed, pair).route() == ModelRoute.PREMIUM)
                ? ModelRoute.PREMIUM
                : ModelRoute.STANDARD;
    }

    private static boolean pending(ClaimedGroup claimed, PlannedGroup.PlannedPair pair) {
        return claimed.pendingPairs().containsKey(pair.pair().candidateId());
    }

    private PlannedGroup planChunk(
            ClaimedGroup claimed,
            EventContext target,
            int chunkIndex,
            int chunkCount,
            List<PlannedGroup.PlannedPair> slice,
            int chunkSize,
            ModelRoute route,
            boolean pendingOnly) {
        var standard = selectEvidence(target, slice, ModelRoute.STANDARD);
        var actual = route == ModelRoute.STANDARD ? standard : selectEvidence(target, slice, route);
        var standardContext = contextFingerprint(target, slice, standard);
        var group = claimed.group();
        var temporalCanonical = slice.stream()
                .map(pair -> pair.pair().sourceEventId() + ":" + pair.pair().evaluationFingerprint() + ":"
                        + pair.temporal().canonical())
                .collect(Collectors.joining(","));
        var groupInput = CausalFingerprint.sha256(String.join(
                "|",
                "group-input-v1",
                group.targetEventId().toString(),
                group.selectedSetFingerprint(),
                chunkIndex + "/" + chunkCount + "/" + chunkSize,
                standardContext,
                temporalCanonical,
                settings.groupPolicyCanonical(),
                analyzerCanonical));
        var pairs = new ArrayList<PlannedGroup.PlannedPair>(slice.size());
        for (int index = 0; index < slice.size(); index++) {
            var pair = slice.get(index);
            if (pendingOnly && !pending(claimed, pair)) continue;
            var selected = new ArrayList<>(actual.sources().get(index));
            selected.addAll(selectedClaims(pair));
            var selectedMechanisms = new ArrayList<PlannedGroup.PlannedMechanism>();
            for (int pathIndex = 0; pathIndex < pair.mechanisms().size(); pathIndex++) {
                selectedMechanisms.add(pair.mechanisms()
                        .get(pathIndex)
                        .withSelectedEvidence(actual.mechanisms().get(index).get(pathIndex)));
            }
            pairs.add(new PlannedGroup.PlannedPair(
                    pair.pair(),
                    pair.sourceFacts(),
                    pair.sourceEvidence(),
                    selected,
                    pair.temporal(),
                    inputFingerprint(groupInput, pair),
                    pair.claims(),
                    selectedMechanisms));
        }
        var chunk = new TargetGroupChunk(
                group,
                chunkIndex,
                chunkCount,
                pairs.stream().map(PlannedGroup.PlannedPair::pair).toList());
        var unused = route == ModelRoute.STANDARD
                && settings.premiumEvidencePerEvent() > settings.standardEvidencePerEvent()
                && (target.evidence().items().size() > standard.target().size()
                        || slice.stream()
                                .anyMatch(pair ->
                                        pair.sourceEvidence().items().size() > settings.standardEvidencePerEvent()
                                                || pair.mechanisms().stream()
                                                        .flatMap(path -> path.intermediates().stream())
                                                        .anyMatch(intermediate -> intermediate
                                                                        .evidence()
                                                                        .items()
                                                                        .size()
                                                                > settings.standardEvidencePerEvent())));
        var hints = pairs.stream()
                .filter(pair -> pending(claimed, pair))
                .flatMap(pair -> work(claimed, pair).qualityHints().stream())
                .distinct()
                .sorted()
                .toList();
        return new PlannedGroup(
                chunk,
                claimed.origin(),
                claimed.readyAt(),
                route,
                target.facts(),
                target.evidence(),
                actual.target(),
                pairs,
                contextFingerprint(target, slice, actual),
                groupInput,
                unused,
                hints);
    }

    public static String inputFingerprint(String groupInputFingerprint, PlannedGroup.PlannedPair pair) {
        return CausalFingerprint.sha256(groupInputFingerprint + "|"
                + pair.pair().sourceEventId() + "|" + pair.pair().evaluationFingerprint() + "|"
                + pair.temporal().canonical());
    }

    private record Selection(
            List<EvidenceItem> target, List<List<EvidenceItem>> sources, List<List<List<EvidenceItem>>> mechanisms) {}

    /** Per-event tier limit, then deterministic truncation of the last pairs to the per-group limit. */
    private Selection selectEvidence(EventContext target, List<PlannedGroup.PlannedPair> slice, ModelRoute route) {
        var perEvent = settings.evidencePerEvent(route);
        var targetItems = EvidenceSelectionPolicy.select(target.evidence().items(), perEvent);
        var sources = new ArrayList<List<EvidenceItem>>();
        var mechanisms = new ArrayList<List<List<EvidenceItem>>>();
        slice.forEach(pair -> sources.add(new ArrayList<>(
                EvidenceSelectionPolicy.select(pair.sourceEvidence().items(), perEvent))));
        slice.forEach(pair -> mechanisms.add(pair.mechanisms().stream()
                .map(path -> {
                    var selected = new ArrayList<EvidenceItem>();
                    selected.addAll(
                            EvidenceSelectionPolicy.select(path.legClaims(), Math.max(1, path.legCount() * perEvent)));
                    path.intermediates().stream()
                            .flatMap(intermediate ->
                                    EvidenceSelectionPolicy.select(
                                            intermediate.evidence().items(), perEvent)
                                            .stream())
                            .forEach(selected::add);
                    return selected.stream().distinct().toList();
                })
                .map(ArrayList::new)
                .map(items -> (List<EvidenceItem>) items)
                .collect(Collectors.toCollection(ArrayList::new))));
        var total = targetItems.size()
                + sources.stream().mapToInt(List::size).sum()
                + mechanisms.stream().flatMap(List::stream).mapToInt(List::size).sum();
        for (int pairIndex = mechanisms.size() - 1;
                pairIndex >= 0 && total > settings.maxEvidencePerGroup();
                pairIndex--) {
            var paths = mechanisms.get(pairIndex);
            for (int pathIndex = paths.size() - 1;
                    pathIndex >= 0 && total > settings.maxEvidencePerGroup();
                    pathIndex--) {
                var items = paths.get(pathIndex);
                while (items.size() > 1 && total > settings.maxEvidencePerGroup()) {
                    items.removeLast();
                    total--;
                }
            }
        }
        for (int index = sources.size() - 1; index >= 0 && total > settings.maxEvidencePerGroup(); index--) {
            var items = sources.get(index);
            while (items.size() > 1 && total > settings.maxEvidencePerGroup()) {
                items.removeLast();
                total--;
            }
        }
        return new Selection(
                targetItems,
                sources.stream().map(List::copyOf).toList(),
                mechanisms.stream()
                        .map(paths -> paths.stream().map(List::copyOf).toList())
                        .toList());
    }

    /**
     * Claims are few and specific to the pair, so one tier-independent limit applies: the STANDARD
     * per-event limit, round-robin over publishers. The selection is the same on both routes.
     */
    private List<EvidenceItem> selectedClaims(PlannedGroup.PlannedPair pair) {
        return EvidenceSelectionPolicy.select(pair.claims(), settings.evidencePerEvent(ModelRoute.STANDARD));
    }

    private String contextFingerprint(EventContext target, List<PlannedGroup.PlannedPair> slice, Selection selection) {
        var sources = new ArrayList<String>(slice.size());
        for (int index = 0; index < slice.size(); index++) {
            var pair = slice.get(index);
            var canonical = eventCanonical(
                    pair.sourceFacts().eventId().toString(),
                    pair.sourceFacts().factsFingerprint(),
                    pair.sourceEvidence(),
                    selection.sources().get(index));
            var claims = selectedClaims(pair);
            // Appended only when present, so pairs without claims keep their earlier fingerprints.
            if (!claims.isEmpty()) {
                canonical += ":claims="
                        + claims.stream()
                                .map(item ->
                                        item.evidenceId() + "/" + item.claim().canonical())
                                .collect(Collectors.joining(","));
            }
            if (!pair.mechanisms().isEmpty()) {
                var paths = new ArrayList<String>();
                for (int pathIndex = 0; pathIndex < pair.mechanisms().size(); pathIndex++) {
                    var path = pair.mechanisms().get(pathIndex);
                    var selected = selection.mechanisms().get(index).get(pathIndex);
                    var events = path.intermediates().stream()
                            .map(intermediate -> eventCanonical(
                                    intermediate.facts().eventId().toString(),
                                            intermediate.facts().factsFingerprint(),
                                    intermediate.evidence(),
                                            selected.stream()
                                                    .filter(item -> item.eventId()
                                                            .equals(intermediate
                                                                    .facts()
                                                                    .eventId()))
                                                    .toList()))
                            .collect(Collectors.joining(">"));
                    var pathEvidence = selected.stream()
                            .map(item -> item.evidenceId() + "/"
                                    + (item.claim() == null
                                            ? "MENTION"
                                            : item.claim().canonical()))
                            .sorted()
                            .collect(Collectors.joining(","));
                    paths.add(path.candidateIds().stream().map(UUID::toString).collect(Collectors.joining(">")) + "="
                            + events + ":evidence=" + pathEvidence);
                }
                canonical += ":mechanisms=" + String.join(",", paths);
            }
            sources.add(canonical);
        }
        return CausalFingerprint.sha256("group-context-v1|"
                + eventCanonical(
                        target.facts().eventId().toString(),
                        target.facts().factsFingerprint(),
                        target.evidence(),
                        selection.target())
                + "|"
                + String.join(";", sources));
    }

    private static String eventCanonical(
            String eventId, String factsFingerprint, EvidenceSet evidence, List<EvidenceItem> selected) {
        return eventId + ":" + factsFingerprint + ":" + evidence.membershipVersion() + ":"
                + evidence.evidenceSetFingerprint() + ":" + evidence.baseline() + ":"
                + selected.stream().map(EvidenceItem::evidenceId).collect(Collectors.joining(","));
    }

    private static ClaimedGroup.PairWork work(ClaimedGroup claimed, PlannedGroup.PlannedPair pair) {
        return claimed.pendingPairs().get(pair.pair().candidateId());
    }

    private Optional<PlannedGroup.PlannedMechanism> mechanism(
            CausalAnalysisStore.MechanismBridge bridge,
            Map<EventVersionKey, EventContext> contexts,
            Map<CausalAnalysisContextProvider.Pair, List<EvidenceItem>> claims) {
        var ordered = new ArrayList<EventContext>();
        var source = contexts.get(bridge.request().source());
        var target = contexts.get(bridge.request().target());
        if (source == null
                || source.status() != EventContext.Status.FOUND
                || target == null
                || target.status() != EventContext.Status.FOUND) {
            return Optional.empty();
        }
        ordered.add(source);
        var intermediates = new ArrayList<PlannedGroup.PlannedIntermediate>();
        for (var key : bridge.intermediates()) {
            var context = contexts.get(key);
            if (context == null
                    || context.status() != EventContext.Status.FOUND
                    || context.evidence().items().isEmpty()) return Optional.empty();
            ordered.add(context);
            intermediates.add(new PlannedGroup.PlannedIntermediate(context.facts(), context.evidence()));
        }
        ordered.add(target);
        for (int index = 1; index < ordered.size(); index++) {
            if (temporal.assess(
                                    ordered.get(index - 1).facts().time(),
                                    ordered.get(index).facts().time())
                            .plausibility()
                    == TemporalAssessment.Plausibility.INCOMPATIBLE) {
                return Optional.empty();
            }
        }
        var legClaims = new ArrayList<EvidenceItem>();
        for (int index = 1; index < ordered.size(); index++) {
            var cause = ordered.get(index - 1).facts().eventId();
            var effect = ordered.get(index).facts().eventId();
            claims.getOrDefault(new CausalAnalysisContextProvider.Pair(cause, effect), List.of()).stream()
                    .filter(item -> positiveClaimFor(item, cause, effect))
                    .forEach(legClaims::add);
        }
        return Optional.of(new PlannedGroup.PlannedMechanism(
                intermediates, List.copyOf(legClaims), List.of(), bridge.candidateIds(), bridge.retrievalRank()));
    }

    private static boolean positiveClaimFor(EvidenceItem item, UUID cause, UUID effect) {
        return PlannedGroup.positiveCanonicalClaim(item, cause, effect);
    }
}
