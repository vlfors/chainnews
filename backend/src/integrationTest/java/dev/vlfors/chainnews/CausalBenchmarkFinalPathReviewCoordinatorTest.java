package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.internal.application.analysis.BoundedDirectedPathSearch;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkFinalPathReviewCoordinatorTest {
    private static final UUID A = id(1);
    private static final UUID B = id(2);
    private static final UUID C = id(3);
    private static final UUID E = id(4);
    private static final UUID D = id(5);

    @Test
    void rejectsHeatwaveToTsunamiShortcutAndReranksToGroundedDemandReservePath() {
        var initial = CausalBenchmarkFinalPathAudit.fromEdges(List.of(
                edge(A, B, "ab", 1),
                edge(B, D, "bd", 1),
                edge(A, C, "ac", 2),
                edge(C, E, "ce", 2),
                edge(E, D, "ed", 2)));

        var outcome = CausalBenchmarkFinalPathReviewCoordinator.execute(
                initial, audit -> List.of(row(audit)), (round, batch) -> {
                    assertThat(round).isEqualTo(1);
                    assertThat(batch.legs()).hasSize(5);
                    var reviews = batch.legs().stream()
                            .map(leg -> new CausalBenchmarkFinalPathAudit.ReviewedLeg(
                                    leg.causeEventId(),
                                    leg.effectEventId(),
                                    "review:" + leg.key(),
                                    leg.causeEventId().equals(A)
                                                    && leg.effectEventId().equals(B)
                                            ? "REJECT"
                                            : "ACCEPT",
                                    leg.causeEventId().equals(A)
                                                    && leg.effectEventId().equals(B)
                                            ? "HYPOTHESIZED"
                                            : "SUPPORTED"))
                            .toList();
                    return new CausalBenchmarkFinalPathReviewExecutor.Execution(
                            batch, "COMPLETED", null, List.of(), reviews, List.of());
                });

        assertThat(outcome.stopReason()).isNull();
        assertThat(outcome.rounds()).hasSize(1);
        var audit = (Map<?, ?>) outcome.pairRows().getFirst().get("finalPathAudit");
        assertThat(audit.get("eventIds")).asList().containsExactly(A, C, E, D);
        assertThat(audit.get("allLegsConfirmed")).isEqualTo(true);
        assertThat(audit.get("evidenceStatus")).isEqualTo("CONFIRMED");
        assertThat(((List<?>) audit.get("legs"))).noneMatch(item -> {
            var leg = (Map<?, ?>) item;
            return A.equals(leg.get("causeEventId")) && B.equals(leg.get("effectEventId"));
        });
    }

    @Test
    void prefersConfirmedAlternativeWhenOtherPathsAreRejectedOrUnresolved() {
        var initial = CausalBenchmarkFinalPathAudit.fromEdges(List.of(
                edge(A, B, "ab", 1), edge(B, D, "bd", 1),
                edge(A, C, "ac", 2), edge(C, D, "cd", 2),
                edge(A, E, "ae", 3), edge(E, D, "ed", 3)));

        var outcome = CausalBenchmarkFinalPathReviewCoordinator.execute(
                initial, audit -> List.of(row(audit)), (round, batch) -> {
                    var reviews = batch.legs().stream()
                            .map(leg -> {
                                var outcomeValue = leg.causeEventId().equals(A)
                                                && leg.effectEventId().equals(B)
                                        ? "DEFER"
                                        : leg.causeEventId().equals(A)
                                                        && leg.effectEventId().equals(C)
                                                ? "REJECT"
                                                : "ACCEPT";
                                return new CausalBenchmarkFinalPathAudit.ReviewedLeg(
                                        leg.causeEventId(),
                                        leg.effectEventId(),
                                        "review:" + leg.key(),
                                        outcomeValue,
                                        "ACCEPT".equals(outcomeValue) ? "SUPPORTED" : "HYPOTHESIZED");
                            })
                            .toList();
                    return new CausalBenchmarkFinalPathReviewExecutor.Execution(
                            batch, "COMPLETED", null, List.of(), reviews, List.of());
                });

        var audit = (Map<?, ?>) outcome.pairRows().getFirst().get("finalPathAudit");
        assertThat(audit.get("eventIds")).asList().containsExactly(A, E, D);
        assertThat(audit.get("allLegsConfirmed")).isEqualTo(true);
        assertThat(outcome.execution().reviewedLegs())
                .filteredOn(review -> "DEFER".equals(review.outcome()))
                .hasSize(1);
        assertThat(outcome.execution().reviewedLegs())
                .filteredOn(review -> "REJECT".equals(review.outcome()))
                .hasSize(1);
    }

    @Test
    void opensTheSeventeenthAlternativeAfterTheFirstSixteenAreRejected() {
        var edges =
                new ArrayList<BoundedDirectedPathSearch.Edge<UUID, CausalBenchmarkFinalPathAudit.EvidenceReference>>();
        var intermediates = new ArrayList<UUID>();
        for (int index = 0; index < 17; index++) {
            var intermediate = id(100 + index);
            intermediates.add(intermediate);
            edges.add(edge(A, intermediate, "a-" + index, index + 1));
            edges.add(edge(intermediate, D, index + "-d", index + 1));
        }
        var batches = new ArrayList<Integer>();

        var outcome = CausalBenchmarkFinalPathReviewCoordinator.execute(
                CausalBenchmarkFinalPathAudit.fromEdges(edges), audit -> List.of(row(audit)), (round, batch) -> {
                    batches.add(batch.legs().size());
                    var accepted = round == 2;
                    var reviews = batch.legs().stream()
                            .map(leg -> new CausalBenchmarkFinalPathAudit.ReviewedLeg(
                                    leg.causeEventId(),
                                    leg.effectEventId(),
                                    "review:" + leg.key(),
                                    accepted ? "ACCEPT" : "REJECT",
                                    accepted ? "SUPPORTED" : "HYPOTHESIZED"))
                            .toList();
                    return new CausalBenchmarkFinalPathReviewExecutor.Execution(
                            batch, "COMPLETED", null, List.of(), reviews, List.of());
                });

        assertThat(batches).containsExactly(32, 2);
        assertThat(outcome.rounds()).hasSize(2);
        var audit = (Map<?, ?>) outcome.pairRows().getFirst().get("finalPathAudit");
        assertThat(audit.get("eventIds")).asList().containsExactly(A, intermediates.getLast(), D);
        assertThat(audit.get("allLegsConfirmed")).isEqualTo(true);
        assertThat(outcome.stopReason()).isNull();
    }

    @Test
    void completedRoundReportRetainsNullableStopReason() {
        var batch = new CausalBenchmarkFinalPathAudit.ReviewBatch(List.of(new CausalBenchmarkFinalPathAudit.ReviewLeg(
                A, D, "ad", "DISCOVERY", "SELECTED:SEARCH", List.of("I01"))));
        var execution = new CausalBenchmarkFinalPathReviewExecutor.Execution(
                batch, "COMPLETED", null, List.of(), List.of(), List.of());

        var report = CausalBenchmarkLiveIT.finalPathRoundReport(execution, 1);

        assertThat(report)
                .containsEntry("execution", "COMPLETED")
                .containsEntry("stopReason", null)
                .containsEntry("round", 1);
    }

    private static Map<String, Object> row(CausalBenchmarkFinalPathAudit audit) {
        return Map.of(
                "id",
                "I01",
                "finalPathAudit",
                audit.find(List.of(A.toString()), List.of(D.toString())).report());
    }

    private static BoundedDirectedPathSearch.Edge<UUID, CausalBenchmarkFinalPathAudit.EvidenceReference> edge(
            UUID source, UUID target, String reference, int rank) {
        return new BoundedDirectedPathSearch.Edge<>(
                source,
                target,
                new CausalBenchmarkFinalPathAudit.EvidenceReference(reference, "DISCOVERY", "SELECTED:SEARCH"),
                rank);
    }

    private static UUID id(int suffix) {
        return UUID.fromString("30000000-0000-0000-0000-%012d".formatted(suffix));
    }
}
