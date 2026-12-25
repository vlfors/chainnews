package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.EventTime;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Provider-neutral input of one LLM call. Every identifier is a batch-local ref
 * ({@code g1}, {@code c1}, {@code v1}, {@code e1}, {@code n1}); canonical IDs stay in {@link LocalRefs}.
 */
public record AnalysisBatchInput(
        UUID batchId,
        ModelRoute route,
        List<CatalogEvent> events,
        List<CatalogEvidence> evidence,
        List<InputGroup> groups,
        boolean crossGroupObservations,
        Map<String, List<String>> qualityHints,
        Map<String, DispatchChannel> dispatchPairWork)
        implements RelationAnalysisInput {
    public AnalysisBatchInput {
        Objects.requireNonNull(batchId, "batchId must not be null");
        Objects.requireNonNull(route, "route must not be null");
        events = List.copyOf(events);
        evidence = List.copyOf(evidence);
        groups = List.copyOf(groups);
        qualityHints = Map.copyOf(qualityHints);
        dispatchPairWork = Map.copyOf(dispatchPairWork);
    }

    public record CatalogEvent(String ref, String eventType, EventTime time, List<EntityRef> entities) {
        public CatalogEvent {
            entities = List.copyOf(entities);
        }
    }

    public record EntityRef(String ref, String role) {}

    /**
     * {@code kind} is MENTION or RELATION_CLAIM. A claim names its cause and effect Events, its
     * claim kind (EXPLICIT/IMPLIED), attribution, cue, hedging and an optional source-stated
     * mechanism; {@code statement} is its quote.
     */
    public record CatalogEvidence(
            String ref,
            String eventRef,
            String publisher,
            Instant publishedAt,
            String language,
            String statement,
            String kind,
            String causeEventRef,
            String effectEventRef,
            String claimKind,
            String attribution,
            String attributedTo,
            Boolean hedged,
            String cue,
            Boolean authorPresentsAsExplanation,
            String polarity,
            Integer contractVersion,
            String mechanism,
            String bindingState,
            Boolean canonicalEvidence) {
        public CatalogEvidence {
            kind = kind == null ? "MENTION" : kind;
        }

        public CatalogEvidence(
                String ref,
                String eventRef,
                String publisher,
                Instant publishedAt,
                String language,
                String statement,
                String kind,
                String causeEventRef,
                String effectEventRef,
                String claimKind,
                String attribution,
                String attributedTo,
                Boolean hedged,
                String cue,
                Boolean authorPresentsAsExplanation,
                String polarity,
                Integer contractVersion,
                String mechanism) {
            this(
                    ref,
                    eventRef,
                    publisher,
                    publishedAt,
                    language,
                    statement,
                    kind,
                    causeEventRef,
                    effectEventRef,
                    claimKind,
                    attribution,
                    attributedTo,
                    hedged,
                    cue,
                    authorPresentsAsExplanation,
                    polarity,
                    contractVersion,
                    mechanism,
                    null,
                    null);
        }

        public CatalogEvidence(
                String ref,
                String eventRef,
                String publisher,
                Instant publishedAt,
                String language,
                String statement,
                String kind,
                String causeEventRef,
                String effectEventRef,
                String claimKind,
                String attribution,
                String attributedTo,
                Boolean hedged,
                String cue,
                Boolean authorPresentsAsExplanation,
                String polarity,
                Integer contractVersion) {
            this(
                    ref,
                    eventRef,
                    publisher,
                    publishedAt,
                    language,
                    statement,
                    kind,
                    causeEventRef,
                    effectEventRef,
                    claimKind,
                    attribution,
                    attributedTo,
                    hedged,
                    cue,
                    authorPresentsAsExplanation,
                    polarity,
                    contractVersion,
                    null,
                    null,
                    null);
        }

        public CatalogEvidence(
                String ref,
                String eventRef,
                String publisher,
                Instant publishedAt,
                String language,
                String statement,
                String kind,
                String causeEventRef,
                String effectEventRef,
                String claimKind,
                String attribution,
                String attributedTo,
                Boolean hedged,
                String cue) {
            this(
                    ref,
                    eventRef,
                    publisher,
                    publishedAt,
                    language,
                    statement,
                    kind,
                    causeEventRef,
                    effectEventRef,
                    claimKind,
                    attribution,
                    attributedTo,
                    hedged,
                    cue,
                    null,
                    null,
                    null,
                    null);
        }

        public CatalogEvidence(
                String ref, String eventRef, String publisher, Instant publishedAt, String language, String statement) {
            this(
                    ref,
                    eventRef,
                    publisher,
                    publishedAt,
                    language,
                    statement,
                    "MENTION",
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null);
        }

        public boolean relationClaim() {
            return "RELATION_CLAIM".equals(kind);
        }
    }

    public record InputGroup(String ref, String targetEventRef, int chunkIndex, int chunkCount, List<InputPair> pairs) {
        public InputGroup {
            pairs = List.copyOf(pairs);
        }
    }

    public record InputPair(
            String ref,
            String sourceEventRef,
            int rank,
            String temporalRelation,
            String temporalPlausibility,
            List<InputMechanismPath> mechanismCandidates) {
        public InputPair {
            mechanismCandidates = List.copyOf(mechanismCandidates == null ? List.of() : mechanismCandidates);
        }

        public InputPair(
                String ref, String sourceEventRef, int rank, String temporalRelation, String temporalPlausibility) {
            this(ref, sourceEventRef, rank, temporalRelation, temporalPlausibility, List.of());
        }
    }

    /** A selected path with up to three intermediate Events and their bounded evidence. */
    public record InputMechanismPath(List<String> intermediateEventRefs, List<String> evidenceRefs, int retrievalRank) {
        public InputMechanismPath {
            intermediateEventRefs = List.copyOf(intermediateEventRefs);
            evidenceRefs = List.copyOf(evidenceRefs);
            if (intermediateEventRefs.isEmpty() || intermediateEventRefs.size() > 3 || retrievalRank <= 0) {
                throw new IllegalArgumentException("invalid mechanism retrieval path");
            }
        }

        public InputMechanismPath(String intermediateEventRef, List<String> evidenceRefs, int retrievalRank) {
            this(List.of(intermediateEventRef), evidenceRefs, retrievalRank);
        }

        public String intermediateEventRef() {
            return intermediateEventRefs.getFirst();
        }
    }

    /** Benchmark accounting metadata; it is deliberately excluded from the provider payload. */
    public enum DispatchChannel {
        SEARCH,
        PROPOSITION,
        OPEN_ENDPOINT
    }
}
