package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.EventFacts;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceSet;
import dev.vlfors.chainnews.causality.internal.domain.GroupPair;
import dev.vlfors.chainnews.causality.internal.domain.TargetGroupChunk;
import dev.vlfors.chainnews.causality.internal.domain.TemporalAssessment;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** A chunk ready for LLM analysis with its exact context, selected evidence and fingerprints. */
public record PlannedGroup(
        TargetGroupChunk chunk,
        GroupOrigin origin,
        Instant readyAt,
        ModelRoute route,
        EventFacts targetFacts,
        EvidenceSet targetEvidence,
        List<EvidenceItem> targetSelected,
        List<PlannedPair> pairs,
        String contextFingerprint,
        String groupInputFingerprint,
        boolean unusedNextTierEvidence,
        List<String> qualityHints) {
    public PlannedGroup {
        Objects.requireNonNull(chunk, "chunk must not be null");
        targetSelected = List.copyOf(targetSelected);
        pairs = List.copyOf(pairs);
        qualityHints = List.copyOf(qualityHints);
    }

    /** The same chunk (context and fingerprints unchanged) asking only about {@code remaining} pairs. */
    public PlannedGroup withPairs(List<PlannedPair> remaining) {
        return new PlannedGroup(
                chunk,
                origin,
                readyAt,
                route,
                targetFacts,
                targetEvidence,
                targetSelected,
                remaining,
                contextFingerprint,
                groupInputFingerprint,
                unusedNextTierEvidence,
                qualityHints);
    }

    /**
     * {@code claims}: every current article relation claim of the pair; {@code sourceSelected} holds the
     * selected source mentions followed by the selected claims.
     */
    public record PlannedPair(
            GroupPair pair,
            EventFacts sourceFacts,
            EvidenceSet sourceEvidence,
            List<EvidenceItem> sourceSelected,
            TemporalAssessment temporal,
            String inputFingerprint,
            List<EvidenceItem> claims,
            List<PlannedMechanism> mechanisms) {
        public PlannedPair {
            sourceSelected = List.copyOf(sourceSelected);
            claims = List.copyOf(claims == null ? List.of() : claims);
            mechanisms = List.copyOf(mechanisms == null ? List.of() : mechanisms);
        }

        public PlannedPair(
                GroupPair pair,
                EventFacts sourceFacts,
                EvidenceSet sourceEvidence,
                List<EvidenceItem> sourceSelected,
                TemporalAssessment temporal,
                String inputFingerprint) {
            this(pair, sourceFacts, sourceEvidence, sourceSelected, temporal, inputFingerprint, List.of(), List.of());
        }

        public PlannedPair(
                GroupPair pair,
                EventFacts sourceFacts,
                EvidenceSet sourceEvidence,
                List<EvidenceItem> sourceSelected,
                TemporalAssessment temporal,
                String inputFingerprint,
                List<EvidenceItem> claims) {
            this(pair, sourceFacts, sourceEvidence, sourceSelected, temporal, inputFingerprint, claims, List.of());
        }
    }

    /**
     * One bounded two- to four-leg retrieval path. {@code legClaims} are source statements for exact adjacent
     * transitions; they make a path reviewable but never turn retrieval into a causal verdict.
     */
    public record PlannedMechanism(
            List<PlannedIntermediate> intermediates,
            List<EvidenceItem> legClaims,
            List<EvidenceItem> selectedEvidence,
            List<UUID> candidateIds,
            int retrievalRank) {
        public PlannedMechanism {
            intermediates = List.copyOf(intermediates);
            legClaims = List.copyOf(legClaims == null ? List.of() : legClaims);
            selectedEvidence = List.copyOf(selectedEvidence == null ? List.of() : selectedEvidence);
            candidateIds = List.copyOf(candidateIds);
            if (intermediates.isEmpty()
                    || intermediates.size() > 3
                    || candidateIds.size() != intermediates.size() + 1
                    || retrievalRank <= 0) {
                throw new IllegalArgumentException("invalid mechanism retrieval path");
            }
        }

        public PlannedMechanism(
                EventFacts intermediateFacts,
                EvidenceSet intermediateEvidence,
                List<EvidenceItem> selectedEvidence,
                UUID firstCandidateId,
                UUID secondCandidateId,
                int retrievalRank) {
            this(
                    List.of(new PlannedIntermediate(intermediateFacts, intermediateEvidence)),
                    List.of(),
                    selectedEvidence,
                    List.of(firstCandidateId, secondCandidateId),
                    retrievalRank);
        }

        public PlannedMechanism(
                List<PlannedIntermediate> intermediates,
                List<EvidenceItem> selectedEvidence,
                List<UUID> candidateIds,
                int retrievalRank) {
            this(intermediates, List.of(), selectedEvidence, candidateIds, retrievalRank);
        }

        public PlannedMechanism withSelectedEvidence(List<EvidenceItem> selected) {
            return new PlannedMechanism(intermediates, legClaims, selected, candidateIds, retrievalRank);
        }

        public int legCount() {
            return intermediates.size() + 1;
        }

        public int groundedLegCount() {
            return (int) legClaims.stream()
                    .filter(item -> item.claim() != null
                            && canonicalClaim(item.claim())
                            && (item.claim().contractVersion() != 2
                                    || Boolean.TRUE.equals(item.claim().authorPresentsAsExplanation())
                                            && "SUPPORTS".equals(item.claim().polarity())))
                    .map(item ->
                            item.claim().causeEventId() + ">" + item.claim().effectEventId())
                    .distinct()
                    .count();
        }

        public EventFacts intermediateFacts() {
            return intermediates.getFirst().facts();
        }

        public EvidenceSet intermediateEvidence() {
            return intermediates.getFirst().evidence();
        }

        public UUID firstCandidateId() {
            return candidateIds.getFirst();
        }

        public UUID secondCandidateId() {
            return candidateIds.get(1);
        }
    }

    public record PlannedIntermediate(EventFacts facts, EvidenceSet evidence) {
        public PlannedIntermediate {
            Objects.requireNonNull(facts);
            Objects.requireNonNull(evidence);
        }
    }

    /** Distinct catalog Events keyed by {@code eventId:factsVersion}. */
    public Map<String, EventFacts> catalogEvents() {
        var result = new LinkedHashMap<String, EventFacts>();
        result.put(key(targetFacts), targetFacts);
        pairs.forEach(pair -> {
            result.put(key(pair.sourceFacts()), pair.sourceFacts());
            pair.mechanisms()
                    .forEach(path -> path.intermediates()
                            .forEach(intermediate -> result.put(key(intermediate.facts()), intermediate.facts())));
        });
        return result;
    }

    /** Distinct catalog evidence keyed by provenance fingerprint. */
    public Map<String, EvidenceItem> catalogEvidence() {
        var result = new LinkedHashMap<String, EvidenceItem>();
        targetSelected.forEach(item -> result.put(item.evidenceId(), item));
        pairs.forEach(pair -> {
            pair.sourceSelected().forEach(item -> result.put(item.evidenceId(), item));
            pair.mechanisms()
                    .forEach(path -> path.selectedEvidence().forEach(item -> result.put(item.evidenceId(), item)));
        });
        return result;
    }

    /** Evidence classes order paid analysis without removing weaker or unfamiliar pairs. */
    public enum EvidenceClass {
        EXACT_RELATION_CLAIM(400),
        FULL_GROUNDED_PATH(300),
        PARTIAL_PATH(200),
        FACT_INFERENCE_PATH(150),
        SEARCH_HYPOTHESIS(100);

        private final int priority;

        EvidenceClass(int priority) {
            this.priority = priority;
        }

        public int priority() {
            return priority;
        }
    }

    /**
     * A mixed chunk is scheduled by its weakest pair. GroupPlanner normally emits homogeneous chunks;
     * the minimum is a safety fence for restored or manually constructed work.
     */
    public int evidencePriority() {
        return pairs.stream()
                .map(pair -> evidenceClass(pair, targetFacts.eventId()))
                .mapToInt(EvidenceClass::priority)
                .min()
                .orElse(0);
    }

    public static EvidenceClass evidenceClass(PlannedPair pair, UUID targetEventId) {
        var direct = pair.claims().stream()
                .anyMatch(item -> item.claim() != null
                        && item.claim().causeEventId().equals(pair.sourceFacts().eventId())
                        && item.claim().effectEventId().equals(targetEventId)
                        && canonicalClaim(item.claim()));
        if (direct) return EvidenceClass.EXACT_RELATION_CLAIM;
        var bestCoverage = pair.mechanisms().stream()
                .mapToInt(path -> groundedLegCount(pair, path, targetEventId))
                .max()
                .orElse(0);
        var full = pair.mechanisms().stream()
                .anyMatch(path -> groundedLegCount(pair, path, targetEventId) == path.legCount());
        if (full) return EvidenceClass.FULL_GROUNDED_PATH;
        if (bestCoverage > 0) return EvidenceClass.PARTIAL_PATH;
        return pair.mechanisms().isEmpty() ? EvidenceClass.SEARCH_HYPOTHESIS : EvidenceClass.FACT_INFERENCE_PATH;
    }

    private static int groundedLegCount(PlannedPair pair, PlannedMechanism path, UUID targetEventId) {
        var nodes = new ArrayList<UUID>();
        nodes.add(pair.sourceFacts().eventId());
        path.intermediates()
                .forEach(intermediate -> nodes.add(intermediate.facts().eventId()));
        nodes.add(targetEventId);
        var covered = 0;
        for (var index = 1; index < nodes.size(); index++) {
            var cause = nodes.get(index - 1);
            var effect = nodes.get(index);
            if (path.legClaims().stream().anyMatch(item -> positiveCanonicalClaim(item, cause, effect))) covered++;
        }
        return covered;
    }

    static boolean positiveCanonicalClaim(EvidenceItem item, UUID cause, UUID effect) {
        var claim = item.claim();
        if (claim == null
                || !cause.equals(claim.causeEventId())
                || !effect.equals(claim.effectEventId())
                || !canonicalClaim(claim)) return false;
        return claim.contractVersion() != 2
                || Boolean.TRUE.equals(claim.authorPresentsAsExplanation()) && "SUPPORTS".equals(claim.polarity());
    }

    static boolean canonicalClaim(EvidenceItem.Claim claim) {
        return claim.canonicalEvidence()
                && ("BOUND".equals(claim.bindingState()) || "LEGACY_BOUND".equals(claim.bindingState()));
    }

    public static String key(EventFacts facts) {
        return facts.eventId() + ":" + facts.factsVersion();
    }
}
