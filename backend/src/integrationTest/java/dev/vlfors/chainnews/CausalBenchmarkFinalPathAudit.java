package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.internal.application.analysis.BoundedDirectedPathSearch;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Read-only benchmark audit of multi-step paths. A stable construction snapshot is reviewed before ordinary
 * weak work opens; one final reread overlays completed supported pair decisions for reporting. Neither snapshot
 * is used as online production context.
 */
final class CausalBenchmarkFinalPathAudit {
    private static final int MINIMUM_HOPS = 2;
    private static final int MAXIMUM_HOPS = 4;
    private static final int MAXIMUM_PATHS = 16;
    private static final int MAXIMUM_STATES_PER_ENDPOINT_PAIR = 100_000;

    private final List<BoundedDirectedPathSearch.Edge<UUID, EvidenceReference>> edges;
    private final Map<String, ReviewedLeg> reviewedLegs;
    private final CausalBenchmarkMechanismBridgeNominator bridgeNominator;

    private CausalBenchmarkFinalPathAudit(
            List<BoundedDirectedPathSearch.Edge<UUID, EvidenceReference>> edges,
            Map<String, ReviewedLeg> reviewedLegs,
            CausalBenchmarkMechanismBridgeNominator bridgeNominator) {
        this.edges = List.copyOf(edges);
        this.reviewedLegs = Map.copyOf(reviewedLegs);
        this.bridgeNominator = Objects.requireNonNull(bridgeNominator);
    }

    static CausalBenchmarkFinalPathAudit load(JdbcClient db) {
        Objects.requireNonNull(db);
        var edges = db.sql("""
                WITH all_evidence_edges AS (
                    SELECT link_id::text AS reference_id, cause_event_id, effect_event_id,
                           CASE strongest_kind WHEN 'EXPLICIT' THEN 1 ELSE 2 END AS edge_rank,
                           'CLAIM' AS evidence_source, strongest_kind AS evidence_kind, 0 AS source_rank
                    FROM candidate_claim_links
                    WHERE status = 'ACTIVE'
                    UNION ALL
                    SELECT link_id::text AS reference_id, cause_event_id, effect_event_id, 1 AS edge_rank,
                           'PROPOSITION' AS evidence_source, 'POSITIVE' AS evidence_kind, 1 AS source_rank
                    FROM candidate_proposition_links
                    WHERE status = 'ACTIVE'
                    UNION ALL
                    SELECT pending.binding_id::text || ':' || admissible.event_id::text AS reference_id,
                           CASE pending.unresolved_side
                               WHEN 'CAUSE' THEN admissible.event_id
                               ELSE pending.resolved_event_id
                           END AS cause_event_id,
                           CASE pending.unresolved_side
                               WHEN 'EFFECT' THEN admissible.event_id
                               ELSE pending.resolved_event_id
                           END AS effect_event_id,
                           20 AS edge_rank, 'DISCOVERY' AS evidence_source,
                           'PENDING_PROPOSITION:' || pending.status AS evidence_kind, 2 AS source_rank
                    FROM candidate_proposition_pending pending
                    CROSS JOIN LATERAL unnest(pending.admissible_event_ids) AS admissible(event_id)
                    WHERE pending.status IN ('PENDING_CAUSE_BINDING', 'PENDING_EFFECT_BINDING')
                      AND pending.resolved_event_id <> admissible.event_id
                    UNION ALL
                    SELECT decision.decision_id::text AS reference_id,
                           hypothesis.source_event_id, hypothesis.target_event_id,
                           CASE decision.evidence_level WHEN 'SUPPORTED' THEN 1 ELSE 2 END AS edge_rank,
                           'DECISION' AS evidence_source, decision.evidence_level AS evidence_kind, 3 AS source_rank
                    FROM relation_hypotheses hypothesis
                    JOIN causal_decisions decision ON decision.decision_id = hypothesis.latest_decision_id
                    WHERE decision.outcome = 'ACCEPT'
                      AND decision.evidence_level IN ('SUPPORTED', 'REPORTED')
                    UNION ALL
                    SELECT result.run_id::text || ':' || result.source_event_id::text || ':'
                           || result.target_event_id::text AS reference_id,
                           result.source_event_id, result.target_event_id,
                           CASE WHEN result.selection_status = 'SELECTED'
                                THEN 100 + result.rank ELSE 1000 + result.rank END AS edge_rank,
                           'DISCOVERY' AS evidence_source,
                           result.selection_status || ':' || result.origin AS evidence_kind,
                           4 AS source_rank
                    FROM candidate_selection_results result
                    JOIN candidate_target_state state
                      ON state.target_event_id = result.target_event_id
                     AND state.active_run_id = result.run_id
                    JOIN candidate_event_facts source
                      ON source.event_id = result.source_event_id
                     AND source.event_facts_version = result.source_event_facts_version
                     AND source.membership_version = result.source_membership_version
                    WHERE result.rank IS NOT NULL
                )
                SELECT DISTINCT ON (cause_event_id, effect_event_id)
                       reference_id, cause_event_id, effect_event_id, edge_rank, evidence_source, evidence_kind
                FROM all_evidence_edges
                ORDER BY cause_event_id, effect_event_id, edge_rank, source_rank, reference_id
                """)
                .query((row, number) -> new BoundedDirectedPathSearch.Edge<>(
                        row.getObject("cause_event_id", UUID.class),
                        row.getObject("effect_event_id", UUID.class),
                        new EvidenceReference(
                                row.getString("reference_id"),
                                row.getString("evidence_source"),
                                row.getString("evidence_kind")),
                        row.getInt("edge_rank")))
                .list();
        return new CausalBenchmarkFinalPathAudit(edges, Map.of(), CausalBenchmarkMechanismBridgeNominator.load(db));
    }

    static CausalBenchmarkFinalPathAudit fromEdges(
            Collection<BoundedDirectedPathSearch.Edge<UUID, EvidenceReference>> edges) {
        return new CausalBenchmarkFinalPathAudit(
                List.copyOf(edges), Map.of(), CausalBenchmarkMechanismBridgeNominator.empty());
    }

    static CausalBenchmarkFinalPathAudit fromEdgesAndNodes(
            Collection<BoundedDirectedPathSearch.Edge<UUID, EvidenceReference>> edges,
            Collection<CausalBenchmarkMechanismBridgeNominator.EventNode> nodes) {
        return new CausalBenchmarkFinalPathAudit(
                List.copyOf(edges), Map.of(), CausalBenchmarkMechanismBridgeNominator.fromNodes(nodes));
    }

    /** Reuses the already loaded graph and overlays every terminal adjacent-leg review. */
    CausalBenchmarkFinalPathAudit withReviewedLegs(Collection<ReviewedLeg> reviews) {
        Objects.requireNonNull(reviews);
        var terminal = new TreeMap<>(reviewedLegs);
        for (var review : reviews) {
            Objects.requireNonNull(review);
            terminal.put(review.key(), review);
        }
        return terminal.equals(reviewedLegs)
                ? this
                : new CausalBenchmarkFinalPathAudit(edges, terminal, bridgeNominator);
    }

    Result find(Collection<String> causeEndpoints, Collection<String> effectEndpoints) {
        var causes = eventIds(causeEndpoints);
        var effects = eventIds(effectEndpoints);
        var candidatesByPath = new LinkedHashMap<String, Candidate>();
        var inspectedStates = 0;
        var truncated = false;
        var augmentedEdges = augmentedEdges(causes, effects);
        var availableEdges = augmentedEdges.stream()
                .filter(edge -> state(edge) != LegState.REJECTED)
                .toList();
        var searchSpaces = new ArrayList<List<BoundedDirectedPathSearch.Edge<UUID, EvidenceReference>>>();
        searchSpaces.add(availableEdges);
        var resolvableEdges = availableEdges.stream()
                .filter(edge -> state(edge) != LegState.UNRESOLVED)
                .toList();
        if (resolvableEdges.size() != availableEdges.size()) searchSpaces.add(resolvableEdges);
        for (var searchEdges : searchSpaces) {
            for (var cause : causes) {
                for (var effect : effects) {
                    if (cause.equals(effect)) continue;
                    var search = BoundedDirectedPathSearch.find(
                            cause,
                            effect,
                            searchEdges,
                            MINIMUM_HOPS,
                            MAXIMUM_HOPS,
                            MAXIMUM_PATHS,
                            MAXIMUM_STATES_PER_ENDPOINT_PAIR);
                    inspectedStates += search.inspectedStates();
                    truncated |= search.truncated();
                    for (var path : search.paths()) {
                        var states = path.edges().stream().map(this::state).toList();
                        var candidate = new Candidate(
                                cause,
                                effect,
                                path,
                                (int) states.stream()
                                        .filter(LegState.UNREVIEWED::equals)
                                        .count(),
                                (int) states.stream()
                                        .filter(LegState.UNRESOLVED::equals)
                                        .count());
                        candidatesByPath.putIfAbsent(pathKey(candidate), candidate);
                    }
                }
            }
        }
        var candidates = new ArrayList<>(candidatesByPath.values());
        candidates.sort(Candidate.ORDER);
        if (candidates.size() > MAXIMUM_PATHS) {
            candidates = new ArrayList<>(candidates.subList(0, MAXIMUM_PATHS));
            truncated = true;
        }
        var best = candidates.isEmpty() ? null : candidates.getFirst();
        return best == null
                ? Result.notFound(augmentedEdges.size(), inspectedStates, truncated)
                : Result.found(best, candidates, augmentedEdges.size(), inspectedStates, truncated, reviewedLegs);
    }

    private List<BoundedDirectedPathSearch.Edge<UUID, EvidenceReference>> augmentedEdges(
            Collection<UUID> causes, Collection<UUID> effects) {
        var result = new LinkedHashMap<String, BoundedDirectedPathSearch.Edge<UUID, EvidenceReference>>();
        edges.forEach(edge -> result.put(key(edge.source(), edge.target()), edge));
        for (var nomination : bridgeNominator.nominate(causes, effects)) {
            result.putIfAbsent(
                    nomination.key(),
                    new BoundedDirectedPathSearch.Edge<>(
                            nomination.source(),
                            nomination.target(),
                            new EvidenceReference(nomination.referenceId(), "DISCOVERY", nomination.evidenceKind()),
                            nomination.rank()));
        }
        return List.copyOf(result.values());
    }

    private static String pathKey(Candidate candidate) {
        var key = new StringBuilder(candidate.source().toString());
        candidate.path().edges().forEach(edge -> key.append('>').append(edge.target()));
        return key.toString();
    }

    private LegState state(BoundedDirectedPathSearch.Edge<UUID, EvidenceReference> edge) {
        if (edge.reference().confirmed()) return LegState.CONFIRMED;
        var review = reviewedLegs.get(key(edge.source(), edge.target()));
        return review == null ? LegState.UNREVIEWED : review.state();
    }

    int edgeCount() {
        return edges.size();
    }

    static boolean confirmed(Result path, Map<String, Object> directPairTrace) {
        // A confirmed A -> B -> ... -> D path is the evidence being evaluated. Requiring a separate accepted
        // A -> D decision would collapse the task back into direct-pair adjudication and make the path circular.
        return path.found() && path.allLegsConfirmed();
    }

    static String decision(Result path, Map<String, Object> directPairTrace) {
        if (!path.found()) return "PATH_NOT_FOUND";
        if (path.unresolvedLegCount() > 0 && path.reviewRequiredLegs().isEmpty()) return "PATH_UNRESOLVED";
        return confirmed(path, directPairTrace) ? "PATH_CONFIRMED" : "PATH_REQUIRES_REVIEW";
    }

    /**
     * Produces one deduplicated run-final review batch. It deliberately does not invoke a model: provider use and
     * budget approval belong to the separately controlled live review phase.
     */
    static Map<String, Object> reviewBatch(List<? extends Map<String, Object>> pairRows) {
        return pendingReviewBatch(pairRows).report("NOT_EXECUTED_NO_PROVIDER_AUTHORIZATION", List.of(), null);
    }

    static ReviewBatch pendingReviewBatch(List<? extends Map<String, Object>> pairRows) {
        return reviewBatch(pairRows, false);
    }

    /** Maximum unique-leg reserve for every currently visible alternative, without dispatching any review. */
    static ReviewBatch reservationReviewBatch(List<? extends Map<String, Object>> pairRows) {
        return reviewBatch(pairRows, true);
    }

    private static ReviewBatch reviewBatch(List<? extends Map<String, Object>> pairRows, boolean alternatives) {
        var unique = new TreeMap<String, PendingLeg>();
        for (var row : pairRows) {
            if (!(row.get("finalPathAudit") instanceof Map<?, ?> audit)) continue;
            Collection<?> legs;
            if (alternatives) {
                if (!(audit.get("alternativePaths") instanceof Collection<?> paths)) continue;
                var collected = new ArrayList<>();
                for (var path : paths) {
                    if (path instanceof Map<?, ?> candidate
                            && candidate.get("reviewRequiredLegs") instanceof Collection<?> required) {
                        collected.addAll(required);
                    }
                }
                legs = collected;
            } else {
                if (!(audit.get("reviewRequiredLegs") instanceof Collection<?> required)) continue;
                legs = required;
            }
            for (var item : legs) {
                if (!(item instanceof Map<?, ?> leg)) continue;
                var cause = String.valueOf(leg.get("causeEventId"));
                var effect = String.valueOf(leg.get("effectEventId"));
                var key = cause + ">" + effect;
                unique.computeIfAbsent(
                                key,
                                ignored -> new PendingLeg(
                                        cause,
                                        effect,
                                        String.valueOf(leg.get("evidenceReference")),
                                        String.valueOf(leg.get("evidenceSource")),
                                        String.valueOf(leg.get("evidenceKind"))))
                        .pairIds()
                        .add(String.valueOf(row.get("id")));
            }
        }
        return new ReviewBatch(unique.values().stream().map(PendingLeg::leg).toList());
    }

    private static String key(UUID cause, UUID effect) {
        return cause + ">" + effect;
    }

    record ReviewBatch(List<ReviewLeg> legs) {
        ReviewBatch {
            legs = List.copyOf(legs);
        }

        boolean required() {
            return !legs.isEmpty();
        }

        String fingerprint() {
            var material = legs.stream()
                    .map(leg -> leg.key() + "|" + leg.evidenceReference() + "|" + leg.evidenceSource() + "|"
                            + leg.evidenceKind())
                    .reduce((left, right) -> left + "\n" + right)
                    .orElse("");
            try {
                return HexFormat.of()
                        .formatHex(
                                MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException("SHA-256 is unavailable", impossible);
            }
        }

        Map<String, Object> report(String execution, List<? extends Map<String, Object>> results, String stopReason) {
            var report = new LinkedHashMap<String, Object>();
            report.put("status", legs.isEmpty() ? "NOT_REQUIRED" : "READY");
            report.put("execution", legs.isEmpty() ? "NOT_REQUIRED" : execution);
            report.put("uniqueLegCount", legs.size());
            report.put("batchFingerprint", fingerprint());
            report.put("legs", legs.stream().map(ReviewLeg::report).toList());
            report.put("results", List.copyOf(results));
            report.put("stopReason", stopReason);
            return report;
        }
    }

    record ReviewLeg(
            UUID causeEventId,
            UUID effectEventId,
            String evidenceReference,
            String evidenceSource,
            String evidenceKind,
            List<String> requestedByPairs) {
        ReviewLeg {
            Objects.requireNonNull(causeEventId);
            Objects.requireNonNull(effectEventId);
            Objects.requireNonNull(evidenceReference);
            Objects.requireNonNull(evidenceSource);
            Objects.requireNonNull(evidenceKind);
            requestedByPairs = List.copyOf(requestedByPairs);
            if (causeEventId.equals(effectEventId)) throw new IllegalArgumentException("review leg must be directed");
        }

        String key() {
            return CausalBenchmarkFinalPathAudit.key(causeEventId, effectEventId);
        }

        Map<String, Object> report() {
            var report = new LinkedHashMap<String, Object>();
            report.put("causeEventId", causeEventId);
            report.put("effectEventId", effectEventId);
            report.put("evidenceReference", evidenceReference);
            report.put("evidenceSource", evidenceSource);
            report.put("evidenceKind", evidenceKind);
            report.put("requestedByPairs", requestedByPairs);
            return report;
        }
    }

    record ReviewedLeg(UUID causeEventId, UUID effectEventId, String reviewId, String outcome, String evidenceLevel) {
        ReviewedLeg {
            Objects.requireNonNull(causeEventId);
            Objects.requireNonNull(effectEventId);
            Objects.requireNonNull(reviewId);
            Objects.requireNonNull(outcome);
            Objects.requireNonNull(evidenceLevel);
        }

        String key() {
            return CausalBenchmarkFinalPathAudit.key(causeEventId, effectEventId);
        }

        boolean confirmed() {
            return "ACCEPT".equals(outcome) && ("SUPPORTED".equals(evidenceLevel) || "REPORTED".equals(evidenceLevel));
        }

        LegState state() {
            if (confirmed()) return LegState.CONFIRMED;
            return "REJECT".equals(outcome) ? LegState.REJECTED : LegState.UNRESOLVED;
        }
    }

    enum LegState {
        CONFIRMED,
        REJECTED,
        UNRESOLVED,
        UNREVIEWED
    }

    private static List<UUID> eventIds(Collection<String> endpoints) {
        var result = new ArrayList<UUID>();
        for (var endpoint : endpoints) {
            if (endpoint == null || endpoint.startsWith("mention:")) continue;
            try {
                result.add(UUID.fromString(endpoint));
            } catch (IllegalArgumentException ignored) {
                // A non-canonical endpoint cannot participate in an event-to-event evidence path.
            }
        }
        return result.stream().distinct().sorted().toList();
    }

    record EvidenceReference(String referenceId, String source, String kind) {
        EvidenceReference {
            Objects.requireNonNull(referenceId);
            Objects.requireNonNull(source);
            Objects.requireNonNull(kind);
        }

        boolean confirmed() {
            return !"DISCOVERY".equals(source);
        }
    }

    private record Candidate(
            UUID source,
            UUID target,
            BoundedDirectedPathSearch.Path<UUID, EvidenceReference> path,
            int unreviewedLegCount,
            int unresolvedLegCount) {
        private static final Comparator<Candidate> ORDER = Comparator
                // A deferred leg cannot complete in this run. Prefer a longer unreviewed alternative that still can.
                .comparingInt((Candidate candidate) -> candidate.unresolvedLegCount() == 0 ? 0 : 1)
                .thenComparingInt(Candidate::unreviewedLegCount)
                .thenComparingInt(Candidate::unresolvedLegCount)
                .thenComparingInt(candidate -> candidate.path.rank())
                .thenComparingInt(candidate -> candidate.path.edges().size())
                .thenComparing(candidate -> candidate.source.toString())
                .thenComparing(candidate -> candidate.target.toString());
    }

    record Result(
            boolean found,
            int graphEdgeCount,
            int inspectedStates,
            boolean truncated,
            UUID sourceEventId,
            UUID targetEventId,
            List<UUID> eventIds,
            List<Map<String, Object>> legs,
            List<Map<String, Object>> reviewRequiredLegs,
            int hopCount,
            int totalRank,
            int confirmedLegCount,
            int unresolvedLegCount,
            boolean allLegsConfirmed,
            List<Map<String, Object>> alternativePaths) {
        Result {
            eventIds = List.copyOf(eventIds);
            legs = List.copyOf(legs);
            reviewRequiredLegs = List.copyOf(reviewRequiredLegs);
            alternativePaths = List.copyOf(alternativePaths);
        }

        private static Result notFound(int graphEdgeCount, int inspectedStates, boolean truncated) {
            return new Result(
                    false,
                    graphEdgeCount,
                    inspectedStates,
                    truncated,
                    null,
                    null,
                    List.of(),
                    List.of(),
                    List.of(),
                    0,
                    0,
                    0,
                    0,
                    false,
                    List.of());
        }

        private static Result found(
                Candidate candidate,
                List<Candidate> alternatives,
                int graphEdgeCount,
                int inspectedStates,
                boolean truncated,
                Map<String, ReviewedLeg> reviewedLegs) {
            var selected = path(candidate, reviewedLegs);
            var alternativePaths = alternatives.stream()
                    .map(item -> path(item, reviewedLegs).report())
                    .toList();
            return new Result(
                    true,
                    graphEdgeCount,
                    inspectedStates,
                    truncated,
                    candidate.source(),
                    candidate.target(),
                    selected.eventIds(),
                    selected.legs(),
                    selected.reviewRequiredLegs(),
                    selected.hopCount(),
                    selected.totalRank(),
                    selected.confirmedLegCount(),
                    selected.unresolvedLegCount(),
                    selected.allLegsConfirmed(),
                    alternativePaths);
        }

        private static PathView path(Candidate candidate, Map<String, ReviewedLeg> reviewedLegs) {
            var pathEdges = candidate.path().edges();
            var eventIds = new ArrayList<UUID>();
            eventIds.add(candidate.source());
            var legs = new ArrayList<Map<String, Object>>();
            var reviewRequired = new ArrayList<Map<String, Object>>();
            var confirmedLegs = 0;
            for (var edge : pathEdges) {
                eventIds.add(edge.target());
                var leg = new LinkedHashMap<String, Object>();
                leg.put("causeEventId", edge.source());
                leg.put("effectEventId", edge.target());
                leg.put("evidenceReference", edge.reference().referenceId());
                leg.put("evidenceSource", edge.reference().source());
                leg.put("evidenceKind", edge.reference().kind());
                leg.put("rank", edge.rank());
                var review = reviewedLegs.get(key(edge.source(), edge.target()));
                var state = edge.reference().confirmed()
                        ? LegState.CONFIRMED
                        : review == null ? LegState.UNREVIEWED : review.state();
                var confirmed = state == LegState.CONFIRMED;
                leg.put(
                        "evidenceStatus",
                        edge.reference().confirmed()
                                ? "CONFIRMED"
                                : state == LegState.CONFIRMED
                                        ? "CONFIRMED_BY_FINAL_REVIEW"
                                        : state == LegState.REJECTED
                                                ? "REJECTED_BY_FINAL_REVIEW"
                                                : state == LegState.UNRESOLVED
                                                        ? "UNRESOLVED_BY_FINAL_REVIEW"
                                                        : "DISCOVERY_ONLY");
                if (review != null) {
                    leg.put("finalReviewId", review.reviewId());
                    leg.put("finalReviewOutcome", review.outcome());
                    leg.put("finalReviewEvidenceLevel", review.evidenceLevel());
                }
                if (confirmed) confirmedLegs++;
                else if (state == LegState.UNREVIEWED && candidate.unresolvedLegCount() == 0) {
                    reviewRequired.add(Map.copyOf(leg));
                }
                legs.add(leg);
            }
            return new PathView(
                    eventIds,
                    legs,
                    reviewRequired,
                    pathEdges.size(),
                    candidate.path().rank(),
                    confirmedLegs,
                    candidate.unresolvedLegCount(),
                    confirmedLegs == pathEdges.size());
        }

        Map<String, Object> report() {
            var report = new LinkedHashMap<String, Object>();
            report.put("status", found ? "FOUND" : "NOT_FOUND");
            report.put("graphLoadedOnce", true);
            report.put("graphEdgeCount", graphEdgeCount);
            report.put("inspectedStates", inspectedStates);
            report.put("truncated", truncated);
            report.put("sourceEventId", sourceEventId);
            report.put("targetEventId", targetEventId);
            report.put("eventIds", eventIds);
            report.put("legs", legs);
            report.put("reviewRequiredLegs", reviewRequiredLegs);
            report.put("hopCount", hopCount);
            report.put("totalRank", totalRank);
            report.put("confirmedLegCount", confirmedLegCount);
            report.put("unresolvedLegCount", unresolvedLegCount);
            report.put("allLegsConfirmed", allLegsConfirmed);
            report.put("alternativePathCount", alternativePaths.size());
            report.put("alternativePaths", alternativePaths);
            report.put(
                    "evidenceStatus",
                    !found
                            ? "NOT_FOUND"
                            : allLegsConfirmed
                                    ? "CONFIRMED"
                                    : unresolvedLegCount > 0 ? "UNRESOLVED" : "REVIEW_REQUIRED");
            return report;
        }
    }

    private record PathView(
            List<UUID> eventIds,
            List<Map<String, Object>> legs,
            List<Map<String, Object>> reviewRequiredLegs,
            int hopCount,
            int totalRank,
            int confirmedLegCount,
            int unresolvedLegCount,
            boolean allLegsConfirmed) {
        private PathView {
            eventIds = List.copyOf(eventIds);
            legs = List.copyOf(legs);
            reviewRequiredLegs = List.copyOf(reviewRequiredLegs);
        }

        private Map<String, Object> report() {
            var report = new LinkedHashMap<String, Object>();
            report.put("eventIds", eventIds);
            report.put("legs", legs);
            report.put("reviewRequiredLegs", reviewRequiredLegs);
            report.put("hopCount", hopCount);
            report.put("totalRank", totalRank);
            report.put("confirmedLegCount", confirmedLegCount);
            report.put("unresolvedLegCount", unresolvedLegCount);
            report.put("allLegsConfirmed", allLegsConfirmed);
            return report;
        }
    }

    private record PendingLeg(
            String causeEventId,
            String effectEventId,
            String evidenceReference,
            String evidenceSource,
            String evidenceKind,
            TreeSet<String> pairIds) {
        private PendingLeg(
                String causeEventId,
                String effectEventId,
                String evidenceReference,
                String evidenceSource,
                String evidenceKind) {
            this(causeEventId, effectEventId, evidenceReference, evidenceSource, evidenceKind, new TreeSet<>());
        }

        private ReviewLeg leg() {
            return new ReviewLeg(
                    UUID.fromString(causeEventId),
                    UUID.fromString(effectEventId),
                    evidenceReference,
                    evidenceSource,
                    evidenceKind,
                    List.copyOf(pairIds));
        }
    }
}
