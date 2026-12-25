package dev.vlfors.chainnews.candidates.internal.domain;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CandidateCoverageReportTest {
    @Test
    void comparesProductionStatesWithTheCompleteDirectedOfflineUniverse() {
        var a = new UUID(0, 1);
        var b = new UUID(0, 2);
        var c = new UUID(0, 3);
        var assessed = new CandidateCoverageReport.Pair(a, b);
        var rankedOut = new CandidateCoverageReport.Pair(b, c);
        var blocked = new CandidateCoverageReport.Pair(c, a);

        var report = CandidateCoverageReport.compare(
                List.of(a, b, c),
                Map.of(
                        assessed, CandidateCoverageReport.State.ASSESSED,
                        rankedOut, CandidateCoverageReport.State.FOUND_RANKED_OUT,
                        blocked, CandidateCoverageReport.State.TECHNICAL_BLOCKED));

        assertThat(report.directedPairCount()).isEqualTo(6);
        assertThat(report.counts())
                .containsEntry(CandidateCoverageReport.State.ASSESSED, 1)
                .containsEntry(CandidateCoverageReport.State.FOUND_RANKED_OUT, 1)
                .containsEntry(CandidateCoverageReport.State.TECHNICAL_BLOCKED, 1)
                .containsEntry(CandidateCoverageReport.State.NOT_DISCOVERED, 3);
        assertThat(report.in(CandidateCoverageReport.State.NOT_DISCOVERED)).hasSize(3);
    }
}
