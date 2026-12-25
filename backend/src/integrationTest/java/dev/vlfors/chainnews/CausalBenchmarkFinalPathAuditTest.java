package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.internal.application.analysis.BoundedDirectedPathSearch;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkFinalPathAuditTest {
    private static final UUID A = id(1);
    private static final UUID B = id(2);
    private static final UUID C = id(3);
    private static final UUID E = id(4);
    private static final UUID D = id(5);

    @Test
    void rejectedShortcutIsExcludedAndTheLongerAlternativeBecomesReviewable() {
        var audit = audit();
        var first = audit.find(List.of(A.toString()), List.of(D.toString()));

        assertThat(first.eventIds()).containsExactly(A, B, D);
        assertThat(first.alternativePaths()).hasSize(2);
        assertThat(first.reviewRequiredLegs()).hasSize(2);

        var reranked = audit.withReviewedLegs(
                        List.of(reviewed(A, B, "ACCEPT", "SUPPORTED"), reviewed(B, D, "REJECT", "HYPOTHESIZED")))
                .find(List.of(A.toString()), List.of(D.toString()));

        assertThat(reranked.eventIds()).containsExactly(A, C, E, D);
        assertThat(reranked.reviewRequiredLegs())
                .extracting(row -> row.get("causeEventId"))
                .containsExactly(A, C, E);
        assertThat(reranked.legs())
                .noneMatch(row -> B.equals(row.get("causeEventId")) && D.equals(row.get("effectEventId")));
    }

    @Test
    void unresolvedShortcutIsRetainedForAuditButDoesNotBlockAReviewableAlternative() {
        var reranked = audit().withReviewedLegs(List.of(reviewed(B, D, "DEFER", "HYPOTHESIZED")))
                .find(List.of(A.toString()), List.of(D.toString()));

        assertThat(reranked.eventIds()).containsExactly(A, C, E, D);
        assertThat(reranked.unresolvedLegCount()).isZero();
        assertThat(reranked.reviewRequiredLegs()).hasSize(3);
    }

    @Test
    void unresolvedFirstSixteenPathsDoNotHideTheNextReviewableAlternative() {
        var edges =
                new ArrayList<BoundedDirectedPathSearch.Edge<UUID, CausalBenchmarkFinalPathAudit.EvidenceReference>>();
        var unresolved =
                IntStream.range(0, 16).mapToObj(index -> id(100 + index)).toList();
        unresolved.forEach(intermediate -> {
            edges.add(edge(A, intermediate, "a-" + intermediate, 1));
            edges.add(edge(intermediate, D, intermediate + "-d", 1));
        });
        edges.add(edge(A, C, "ac", 20));
        edges.add(edge(C, E, "ce", 20));
        edges.add(edge(E, D, "ed", 20));
        var reviews = unresolved.stream()
                .map(intermediate -> reviewed(intermediate, D, "DEFER", "HYPOTHESIZED"))
                .toList();

        var result = CausalBenchmarkFinalPathAudit.fromEdges(edges)
                .withReviewedLegs(reviews)
                .find(List.of(A.toString()), List.of(D.toString()));

        assertThat(result.eventIds()).containsExactly(A, C, E, D);
        assertThat(result.unresolvedLegCount()).isZero();
        assertThat(result.reviewRequiredLegs()).hasSize(3);
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void exposesBothCurrentPathBatchAndUniqueUnionAcrossAlternatives() {
        var row = Map.<String, Object>of(
                "id",
                "I01",
                "finalPathAudit",
                audit().find(List.of(A.toString()), List.of(D.toString())).report());

        assertThat(CausalBenchmarkFinalPathAudit.pendingReviewBatch(List.of(row))
                        .legs())
                .hasSize(2);
        assertThat(CausalBenchmarkFinalPathAudit.reservationReviewBatch(List.of(row))
                        .legs())
                .hasSize(5);
    }

    @Test
    void firstFullyConfirmedAlternativeBecomesTheSavedResultWithoutDirectEndpointProof() {
        var result = audit().withReviewedLegs(List.of(
                        reviewed(A, B, "ACCEPT", "SUPPORTED"),
                        reviewed(B, D, "REJECT", "HYPOTHESIZED"),
                        reviewed(A, C, "ACCEPT", "SUPPORTED"),
                        reviewed(C, E, "ACCEPT", "SUPPORTED"),
                        reviewed(E, D, "ACCEPT", "REPORTED")))
                .find(List.of(A.toString()), List.of(D.toString()));

        assertThat(result.eventIds()).containsExactly(A, C, E, D);
        assertThat(result.allLegsConfirmed()).isTrue();
        assertThat(CausalBenchmarkFinalPathAudit.decision(result, Map.of())).isEqualTo("PATH_CONFIRMED");
    }

    @Test
    void isolatedUnknownIntermediatesAreNominatedWithoutCreatingAnUnrelatedTemporalLeg() {
        var location = id(900);
        var audit = CausalBenchmarkFinalPathAudit.fromEdgesAndNodes(
                List.of(),
                List.of(
                        node(A, "2026-11-10T09:00:00Z", Set.of(location), "record", "heatwave", "temperatures"),
                        node(B, "2026-11-11T13:00:00Z", Set.of(), "record", "electricity", "demand", "reserve"),
                        node(C, "2026-11-11T15:00:00Z", Set.of(location), "tsunami", "terminal", "damage"),
                        node(D, "2026-11-12T16:00:00Z", Set.of(), "prices", "demand", "reserve")));

        var result = audit.find(List.of(A.toString()), List.of(D.toString()));

        assertThat(result.found()).isTrue();
        assertThat(result.eventIds()).containsExactly(A, B, D);
        assertThat(result.reviewRequiredLegs())
                .hasSize(2)
                .allSatisfy(
                        leg -> assertThat(leg.get("evidenceKind").toString()).startsWith("BOUNDED_CANONICAL_BRIDGE:"));
        assertThat(result.alternativePaths())
                .noneSatisfy(path -> assertThat(path.get("eventIds")).asList().contains(C));
    }

    private static CausalBenchmarkFinalPathAudit audit() {
        return CausalBenchmarkFinalPathAudit.fromEdges(List.of(
                edge(A, B, "ab", 1),
                edge(B, D, "bd", 1),
                edge(A, C, "ac", 2),
                edge(C, E, "ce", 2),
                edge(E, D, "ed", 2)));
    }

    private static BoundedDirectedPathSearch.Edge<UUID, CausalBenchmarkFinalPathAudit.EvidenceReference> edge(
            UUID source, UUID target, String reference, int rank) {
        return new BoundedDirectedPathSearch.Edge<>(
                source,
                target,
                new CausalBenchmarkFinalPathAudit.EvidenceReference(reference, "DISCOVERY", "SELECTED:SEARCH"),
                rank);
    }

    private static CausalBenchmarkFinalPathAudit.ReviewedLeg reviewed(
            UUID source, UUID target, String outcome, String evidenceLevel) {
        return new CausalBenchmarkFinalPathAudit.ReviewedLeg(
                source, target, "review:" + source + ":" + target, outcome, evidenceLevel);
    }

    private static UUID id(int suffix) {
        return UUID.fromString("10000000-0000-0000-0000-%012d".formatted(suffix));
    }

    private static CausalBenchmarkMechanismBridgeNominator.EventNode node(
            UUID id, String time, Set<UUID> locations, String... tokens) {
        return new CausalBenchmarkMechanismBridgeNominator.EventNode(
                id,
                Instant.parse(time),
                null,
                Instant.parse(time),
                Set.of(id(10_000 + Math.abs(id.hashCode() % 1000))),
                Set.of(),
                locations,
                Set.of(tokens));
    }
}
