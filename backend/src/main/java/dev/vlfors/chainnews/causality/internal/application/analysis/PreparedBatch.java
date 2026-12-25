package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;
import dev.vlfors.chainnews.causality.internal.domain.EventFacts;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Immutable composition of one provider call: canonically ordered groups, the rendered
 * provider-neutral input and the local-ref mapping. {@code batchFingerprint} covers the exact
 * composition, context, chunk metadata, analyzer resources and estimator version.
 */
public record PreparedBatch(
        UUID batchId,
        String batchFingerprint,
        ModelRoute route,
        List<PlannedGroup> groups,
        AnalysisBatchInput input,
        Map<String, String> refs,
        long estimatedInputTokens,
        long estimatedOutputTokens) {
    public PreparedBatch {
        groups = List.copyOf(groups);
        refs = Map.copyOf(refs);
    }

    public static PreparedBatch prepare(
            UUID batchId,
            ModelRoute route,
            List<PlannedGroup> selected,
            boolean crossGroupObservations,
            String analyzerCanonical,
            String estimatorVersion,
            long estimatedInputTokens,
            long estimatedOutputTokens) {
        Objects.requireNonNull(batchId, "batchId must not be null");
        var groups = selected.stream().sorted(BatchAssembler.FAIRNESS).toList();
        var refs = new LocalRefs();
        var events = new TreeMap<String, EventFacts>();
        var evidence = new TreeMap<String, EvidenceItem>();
        var evidenceEvent = new TreeMap<String, String>();
        var claimEvents = new TreeMap<String, List<String>>();
        groups.forEach(group -> {
            events.putAll(group.catalogEvents());
            var targetKey = PlannedGroup.key(group.targetFacts());
            group.targetSelected().forEach(item -> {
                evidence.put(targetKey + ":" + item.evidenceId(), item);
                evidenceEvent.put(targetKey + ":" + item.evidenceId(), targetKey);
            });
            group.pairs()
                    .forEach(pair -> pair.sourceSelected().forEach(item -> {
                        var sourceKey = PlannedGroup.key(pair.sourceFacts());
                        // A claim belongs to its pair: the same quote under another target is another item.
                        var key = item.claim() == null
                                ? sourceKey + ":" + item.evidenceId()
                                : sourceKey + ">" + targetKey + ":" + item.evidenceId();
                        evidence.put(key, item);
                        evidenceEvent.put(key, sourceKey);
                        if (item.claim() != null) {
                            var causeIsSource = item.claim()
                                    .causeEventId()
                                    .equals(pair.sourceFacts().eventId());
                            claimEvents.put(
                                    key, causeIsSource ? List.of(sourceKey, targetKey) : List.of(targetKey, sourceKey));
                        }
                    }));
            group.pairs()
                    .forEach(pair -> pair.mechanisms()
                            .forEach(path -> path.selectedEvidence().forEach(item -> {
                                var pathEvents = mechanismEventKeys(group, pair, path);
                                var ownerKey = pathEvents.get(item.eventId());
                                if (ownerKey == null)
                                    throw new IllegalStateException("mechanism evidence belongs to another Event");
                                var key = mechanismEvidenceKey(item, pathEvents);
                                evidence.put(key, item);
                                evidenceEvent.put(key, ownerKey);
                                if (item.claim() != null) {
                                    claimEvents.put(
                                            key,
                                            List.of(
                                                    pathEvents.get(item.claim().causeEventId()),
                                                    pathEvents.get(item.claim().effectEventId())));
                                }
                            })));
        });
        var eventRefs = new TreeMap<String, String>();
        var catalogEvents = events.entrySet().stream()
                .map(entry -> {
                    var ref = refs.assign("v", entry.getKey());
                    eventRefs.put(entry.getKey(), ref);
                    var facts = entry.getValue();
                    var entities = facts.entities().stream()
                            .sorted(Comparator.comparing(EventFacts.Entity::policyKey)
                                    .thenComparing(EventFacts.Entity::role))
                            .map(entity -> new AnalysisBatchInput.EntityRef(
                                    refs.assign("n", entity.policyKey()), entity.role()))
                            .toList();
                    return new AnalysisBatchInput.CatalogEvent(ref, facts.eventType(), facts.time(), entities);
                })
                .toList();
        var evidenceRefs = new TreeMap<String, String>();
        var catalogEvidence = evidence.entrySet().stream()
                .map(entry -> {
                    var item = entry.getValue();
                    var ref = refs.assign("e", entry.getKey());
                    evidenceRefs.put(entry.getKey(), ref);
                    var eventRef = eventRefs.get(evidenceEvent.get(entry.getKey()));
                    if (item.claim() == null) {
                        return new AnalysisBatchInput.CatalogEvidence(
                                ref, eventRef, item.publisher(), item.publishedAt(), item.language(), item.statement());
                    }
                    var claimed = claimEvents.get(entry.getKey());
                    var claim = item.claim();
                    return new AnalysisBatchInput.CatalogEvidence(
                            ref,
                            eventRef,
                            item.publisher(),
                            item.publishedAt(),
                            item.language(),
                            item.statement(),
                            EvidenceItem.RELATION_CLAIM,
                            eventRefs.get(claimed.get(0)),
                            eventRefs.get(claimed.get(1)),
                            claim.kind(),
                            claim.attribution(),
                            claim.attributedTo(),
                            claim.hedged(),
                            claim.cue(),
                            claim.authorPresentsAsExplanation(),
                            claim.polarity(),
                            claim.contractVersion(),
                            claim.mechanism(),
                            claim.bindingState(),
                            claim.canonicalEvidence());
                })
                .toList();
        var inputGroups = groups.stream()
                .map(group -> new AnalysisBatchInput.InputGroup(
                        refs.assign("g", group.chunk().key()),
                        eventRefs.get(PlannedGroup.key(group.targetFacts())),
                        group.chunk().chunkIndex(),
                        group.chunk().chunkCount(),
                        group.pairs().stream()
                                .map(pair -> new AnalysisBatchInput.InputPair(
                                        refs.assign(
                                                "c", pair.pair().candidateId().toString()),
                                        eventRefs.get(PlannedGroup.key(pair.sourceFacts())),
                                        pair.pair().rank(),
                                        pair.temporal().relation().name(),
                                        pair.temporal().plausibility().name(),
                                        pair.mechanisms().stream()
                                                .map(path -> new AnalysisBatchInput.InputMechanismPath(
                                                        path.intermediates().stream()
                                                                .map(intermediate -> eventRefs.get(
                                                                        PlannedGroup.key(intermediate.facts())))
                                                                .toList(),
                                                        path.selectedEvidence().stream()
                                                                .map(item -> {
                                                                    var pathEvents =
                                                                            mechanismEventKeys(group, pair, path);
                                                                    return evidenceRefs.get(
                                                                            mechanismEvidenceKey(item, pathEvents));
                                                                })
                                                                .toList(),
                                                        path.retrievalRank()))
                                                .toList()))
                                .toList()))
                .toList();
        var hints = new TreeMap<String, List<String>>();
        groups.forEach(group -> {
            if (!group.qualityHints().isEmpty())
                hints.put(refs.assign("g", group.chunk().key()), group.qualityHints());
        });
        var dispatchPairWork = new TreeMap<String, AnalysisBatchInput.DispatchChannel>();
        groups.forEach(group -> dispatchPairWork.putAll(dispatchPairWork(group)));
        var input = new AnalysisBatchInput(
                batchId,
                route,
                catalogEvents,
                catalogEvidence,
                inputGroups,
                crossGroupObservations,
                hints,
                dispatchPairWork);
        var fingerprint = CausalFingerprint.sha256("causal-batch-v1|" + route + "|" + analyzerCanonical + "|"
                + estimatorVersion + "|" + crossGroupObservations + "|"
                + groups.stream()
                        .map(group -> group.chunk().key() + "=" + group.groupInputFingerprint())
                        .collect(Collectors.joining(",")));
        return new PreparedBatch(
                batchId, fingerprint, route, groups, input, refs.asMap(), estimatedInputTokens, estimatedOutputTokens);
    }

    /** Stable paid-work metadata for one indivisible deterministic chunk. */
    public static Map<String, AnalysisBatchInput.DispatchChannel> dispatchPairWork(PlannedGroup group) {
        var result = new TreeMap<String, AnalysisBatchInput.DispatchChannel>();
        group.pairs()
                .forEach(pair -> result.put(
                        "candidate:" + pair.pair().candidateId(),
                        PlannedGroup.evidenceClass(pair, group.targetFacts().eventId())
                                        == PlannedGroup.EvidenceClass.EXACT_RELATION_CLAIM
                                ? AnalysisBatchInput.DispatchChannel.PROPOSITION
                                : AnalysisBatchInput.DispatchChannel.SEARCH));
        return Map.copyOf(result);
    }

    /** Canonical evidence id behind an {@code e} ref ({@code eventId:factsVersion:evidenceId}). */
    public static String evidenceIdOf(String canonicalRefValue) {
        return canonicalRefValue.substring(canonicalRefValue.lastIndexOf(':') + 1);
    }

    private static Map<UUID, String> mechanismEventKeys(
            PlannedGroup group, PlannedGroup.PlannedPair pair, PlannedGroup.PlannedMechanism path) {
        var result = new TreeMap<UUID, String>();
        result.put(pair.sourceFacts().eventId(), PlannedGroup.key(pair.sourceFacts()));
        path.intermediates()
                .forEach(intermediate ->
                        result.put(intermediate.facts().eventId(), PlannedGroup.key(intermediate.facts())));
        result.put(group.targetFacts().eventId(), PlannedGroup.key(group.targetFacts()));
        return result;
    }

    private static String mechanismEvidenceKey(EvidenceItem item, Map<UUID, String> pathEvents) {
        if (item.claim() == null) return pathEvents.get(item.eventId()) + ":" + item.evidenceId();
        var cause = pathEvents.get(item.claim().causeEventId());
        var effect = pathEvents.get(item.claim().effectEventId());
        if (cause == null || effect == null) {
            throw new IllegalStateException("mechanism claim does not bind an adjacent path leg");
        }
        return cause + ">" + effect + ":" + item.evidenceId();
    }

    public int pairCount() {
        return groups.stream().mapToInt(group -> group.pairs().size()).sum();
    }
}
