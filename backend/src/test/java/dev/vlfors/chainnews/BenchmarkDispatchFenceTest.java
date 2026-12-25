package dev.vlfors.chainnews;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BenchmarkDispatchFenceTest {
    @AfterEach
    void reset() {
        BenchmarkDispatchFence.reset();
    }

    @Test
    void ordinaryTrafficKeepsNoHistoryBeforeOrAfterABenchmark() {
        var empty = BenchmarkDispatchFence.snapshot();
        BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.EXTRACTION, 0);
        BenchmarkDispatchFence.recordUsage(7, 3);
        BenchmarkDispatchFence.recordUnknownUsage();
        BenchmarkDispatchFence.admitAnalysis(search("candidate:ordinary"));
        BenchmarkDispatchFence.admitReview("candidate:ordinary", "TERRA");
        var selection = BenchmarkDispatchFence.selectAnalysisChunks(
                List.of(new BenchmarkDispatchFence.AnalysisChunk("ordinary", search("candidate:ordinary"))));
        assertThat(selection.admittedChunkKeys()).containsExactly("ordinary");
        assertThat(selection.deferredReasons()).isEmpty();
        assertThat(BenchmarkDispatchFence.snapshot()).isEqualTo(empty);

        BenchmarkDispatchFence.configure(limits(10, 2, 4, 2, 0, 0));
        BenchmarkDispatchFence.admitAnalysis(search("candidate:benchmark"));
        assertThat(BenchmarkDispatchFence.snapshot().uniqueAnalysisPairs()).isOne();

        BenchmarkDispatchFence.reset();
        BenchmarkDispatchFence.admitAnalysis(search("candidate:later"));
        assertThat(BenchmarkDispatchFence.snapshot()).isEqualTo(empty);
    }

    @Test
    void unknownProviderUsageClosesAnExplicitlyLimitedBenchmark() {
        BenchmarkDispatchFence.configure(limits(10, 2, 4, 2, 0, 0));
        BenchmarkDispatchFence.recordUnknownUsage();

        assertThat(BenchmarkDispatchFence.snapshot()).satisfies(snapshot -> {
            assertThat(snapshot.closed()).isTrue();
            assertThat(snapshot.stopReason()).isEqualTo("PROVIDER_TOKEN_USAGE_UNAVAILABLE");
        });
    }

    @Test
    void businessValidationLeavesBudgetReconciliationToTheProviderWhenLocalUsageIsIncomplete() {
        BenchmarkDispatchFence.configure(new BenchmarkDispatchFence.Limits(
                4, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, 0, 0, Long.MAX_VALUE, Long.MAX_VALUE, 0));

        BenchmarkDispatchFence.recordUnknownUsage();

        assertThat(BenchmarkDispatchFence.snapshot()).satisfies(snapshot -> {
            assertThat(snapshot.closed()).isFalse();
            assertThat(snapshot.usageAccountingComplete()).isFalse();
            assertThat(snapshot.stopReason()).isNull();
        });
    }

    @Test
    void countsStablePairOnlyOnceButEveryRedriveAsAnAttempt() {
        BenchmarkDispatchFence.configure(limits(10, 2, 4, 2, 0, 0));
        freeze("candidate:a", "candidate:b");

        BenchmarkDispatchFence.admitAnalysis(search("candidate:a"));
        BenchmarkDispatchFence.admitAnalysis(search("candidate:a"));
        BenchmarkDispatchFence.admitAnalysis(search("candidate:b"));

        var before = BenchmarkDispatchFence.snapshot();
        assertThat(before.uniqueAnalysisPairs()).isEqualTo(2);
        assertThat(before.analysisPairAttempts()).isEqualTo(3);
        BenchmarkDispatchFence.admitAnalysis(search("candidate:a"));
        assertThat(BenchmarkDispatchFence.snapshot().analysisPairAttempts()).isEqualTo(4);
        assertThat(BenchmarkDispatchFence.snapshot().exhaustedAnalysisLimits())
                .contains(BenchmarkDispatchFence.AnalysisLimit.PAIR_ATTEMPT);
        assertThatThrownBy(() -> BenchmarkDispatchFence.admitAnalysis(search("candidate:a")))
                .isInstanceOf(BenchmarkDispatchFence.BenchmarkDispatchDeferredException.class)
                .hasMessageContaining("PAIR_ATTEMPT_LIMIT");
        assertThat(BenchmarkDispatchFence.snapshot().closed()).isFalse();
    }

    @Test
    void repairCallConsumesOnlyCallBudget() {
        BenchmarkDispatchFence.configure(limits(2, 2, 2, 2, 0, 0));
        freeze("candidate:a");

        BenchmarkDispatchFence.admitAnalysis(search("candidate:a"));
        BenchmarkDispatchFence.admitAnalysis(Map.of());

        assertThat(BenchmarkDispatchFence.snapshot()).satisfies(snapshot -> {
            assertThat(snapshot.calls()).isEqualTo(2);
            assertThat(snapshot.uniqueAnalysisPairs()).isEqualTo(1);
            assertThat(snapshot.analysisPairAttempts()).isEqualTo(1);
        });
    }

    @Test
    void fullCycleReserveDefersNewPairsAndReturnsUnusedSolCapacity() {
        BenchmarkDispatchFence.configure(new BenchmarkDispatchFence.Limits(5, 2, 2, 2, 0, 0, 100, 50, 2));
        freeze("candidate:a", "candidate:b");

        BenchmarkDispatchFence.admitAnalysis(search("candidate:a"));
        var blocked = BenchmarkDispatchFence.selectAnalysisChunks(
                List.of(new BenchmarkDispatchFence.AnalysisChunk("b", search("candidate:b"))));
        assertThat(blocked.deferredReasons()).containsEntry("b", "REVIEW_CALL_RESERVE");
        assertThat(BenchmarkDispatchFence.snapshot().reservedReviewCalls()).isEqualTo(2);

        BenchmarkDispatchFence.admitReview("candidate:a", "TERRA");
        BenchmarkDispatchFence.completeReview("candidate:a", false);
        assertThat(BenchmarkDispatchFence.snapshot().reservedReviewCalls()).isZero();

        var admitted = BenchmarkDispatchFence.selectAnalysisChunks(
                List.of(new BenchmarkDispatchFence.AnalysisChunk("b", search("candidate:b"))));
        assertThat(admitted.admittedChunkKeys()).containsExactly("b");
        BenchmarkDispatchFence.admitAnalysis(search("candidate:b"));
        assertThat(BenchmarkDispatchFence.snapshot()).satisfies(snapshot -> {
            assertThat(snapshot.calls()).isEqualTo(3);
            assertThat(snapshot.reservedReviewCalls()).isEqualTo(2);
        });
    }

    @Test
    void finalPathReserveHasPriorityAndBlocksWeakPairsUntilUnusedCapacityIsReturned() {
        BenchmarkDispatchFence.configure(new BenchmarkDispatchFence.Limits(7, 2, 2, 2, 0, 0, 100, 50, 2));
        BenchmarkDispatchFence.pausePaidAnalysis();
        BenchmarkDispatchFence.freezeAnalysisManifest(Set.of("candidate:weak"));
        var reservation = BenchmarkDispatchFence.reserveFinalReviewCapacity("path-plan", 6);

        assertThat(reservation.maximumCalls()).isEqualTo(6);
        assertThat(BenchmarkDispatchFence.snapshot().paidAnalysisOpen()).isFalse();
        assertThatThrownBy(BenchmarkDispatchFence::openPaidAnalysis)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("priority final-path review");
        assertThatThrownBy(() -> BenchmarkDispatchFence.admitAnalysis(search("candidate:weak")))
                .isInstanceOf(BenchmarkDispatchFence.BenchmarkDispatchClosedException.class)
                .hasMessageContaining("PAID_ANALYSIS_NOT_OPEN");
        assertThat(BenchmarkDispatchFence.snapshot().calls()).isZero();

        // Final-path calls remain available while the lower-priority analysis queue is paused.
        BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.FINAL_REVIEW, 0);
        BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.FINAL_REVIEW, 0);
        assertThat(BenchmarkDispatchFence.releaseFinalReviewCapacity("path-plan"))
                .isEqualTo(4);

        BenchmarkDispatchFence.openPaidAnalysis();
        BenchmarkDispatchFence.admitAnalysis(search("candidate:weak"));
        assertThat(BenchmarkDispatchFence.snapshot()).satisfies(snapshot -> {
            assertThat(snapshot.calls()).isEqualTo(3);
            assertThat(snapshot.finalReviewReservedCalls()).isZero();
            assertThat(snapshot.uniqueAnalysisPairs()).isEqualTo(1);
        });
    }

    @Test
    void admissionPreflightCanRunLunaWhileTerraAndSolRemainFenced() {
        BenchmarkDispatchFence.configure(new BenchmarkDispatchFence.Limits(5, 2, 2, 2, 0, 0, 100, 50, 1));
        BenchmarkDispatchFence.pausePaidAnalysis();
        BenchmarkDispatchFence.freezeAnalysisManifest(Set.of("candidate:a"));

        BenchmarkDispatchFence.openPaidAnalysisOnly();
        BenchmarkDispatchFence.admitAnalysis(search("candidate:a"));

        assertThat(BenchmarkDispatchFence.stageOpen(BenchmarkDispatchFence.Stage.ANALYSIS))
                .isTrue();
        assertThat(BenchmarkDispatchFence.stageOpen(BenchmarkDispatchFence.Stage.REVIEW))
                .isFalse();
        assertThat(BenchmarkDispatchFence.snapshot().paidReviewOpen()).isFalse();
        assertThatThrownBy(() -> BenchmarkDispatchFence.admitReview("candidate:a", "TERRA"))
                .isInstanceOf(BenchmarkDispatchFence.BenchmarkDispatchClosedException.class)
                .hasMessageContaining("PAID_REVIEW_NOT_OPEN");

        BenchmarkDispatchFence.openPaidReview();
        BenchmarkDispatchFence.admitReview("candidate:a", "TERRA");

        assertThat(BenchmarkDispatchFence.snapshot().paidReviewOpen()).isTrue();
        assertThat(BenchmarkDispatchFence.snapshot().calls()).isEqualTo(2);
    }

    @Test
    void finalPathReserveDoesNotBecomeASecondCallCeilingWhenNewPathsAppear() {
        BenchmarkDispatchFence.configure(new BenchmarkDispatchFence.Limits(6, 2, 2, 2, 0, 0, 100, 50, 0));
        BenchmarkDispatchFence.pausePaidAnalysis();
        BenchmarkDispatchFence.reserveFinalReviewCapacity("path-plan", 3);

        assertThatThrownBy(() -> BenchmarkDispatchFence.reserveFinalReviewCapacity("other-plan", 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("another final review plan");
        BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.FINAL_REVIEW, 0);
        BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.FINAL_REVIEW, 0);
        BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.FINAL_REVIEW, 0);
        BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.FINAL_REVIEW, 0);
        BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.FINAL_REVIEW, 0);
        BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.FINAL_REVIEW, 0);

        assertThatThrownBy(() -> BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.FINAL_REVIEW, 0))
                .isInstanceOf(BenchmarkDispatchFence.BenchmarkDispatchClosedException.class)
                .hasMessageContaining("CALL_LIMIT");
        assertThat(BenchmarkDispatchFence.snapshot().calls()).isEqualTo(6);
    }

    @Test
    void businessValidationConfigurationStopsOnlyAtTheGlobalCallLimit() {
        BenchmarkDispatchFence.configure(new BenchmarkDispatchFence.Limits(
                4, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, 0, 0, Long.MAX_VALUE, Long.MAX_VALUE, 0));
        freeze("candidate:a", "candidate:b", "candidate:c", "candidate:d");

        BenchmarkDispatchFence.admitAnalysis(search("candidate:a"));
        BenchmarkDispatchFence.admitAnalysis(search("candidate:b"));
        BenchmarkDispatchFence.admitAnalysis(search("candidate:c"));
        BenchmarkDispatchFence.admitAnalysis(search("candidate:d"));

        assertThat(BenchmarkDispatchFence.snapshot().exhaustedAnalysisLimits()).isEmpty();
        assertThatThrownBy(() -> BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.FINAL_REVIEW, 0))
                .isInstanceOf(BenchmarkDispatchFence.BenchmarkDispatchClosedException.class)
                .hasMessageContaining("CALL_LIMIT");
    }

    @Test
    void lunaCanReturnTheWholeReviewReserveWithoutDroppingTheAnalyzedPair() {
        BenchmarkDispatchFence.configure(new BenchmarkDispatchFence.Limits(4, 2, 2, 2, 0, 0, 100, 50, 2));
        freeze("candidate:a", "candidate:b");

        BenchmarkDispatchFence.admitAnalysis(search("candidate:a"));
        BenchmarkDispatchFence.releaseReviewReservation("candidate:a");
        BenchmarkDispatchFence.admitAnalysis(search("candidate:b"));

        assertThat(BenchmarkDispatchFence.snapshot().uniqueAnalysisPairs()).isEqualTo(2);
    }

    @Test
    void capsSearchAndKeepsSeparatePropositionAndOpenCapacity() {
        BenchmarkDispatchFence.configure(limits(10, 6, 10, 2, 1, 1));
        freeze("candidate:a", "candidate:b", "candidate:c", "candidate:d", "candidate:p", "open:o");

        BenchmarkDispatchFence.admitAnalysis(search("candidate:a"));
        BenchmarkDispatchFence.admitAnalysis(search("candidate:b"));
        assertThatThrownBy(() -> BenchmarkDispatchFence.admitAnalysis(search("candidate:c")))
                .isInstanceOf(BenchmarkDispatchFence.BenchmarkDispatchDeferredException.class)
                .hasMessageContaining("SEARCH_UNIQUE_PAIR_LIMIT");

        assertThat(BenchmarkDispatchFence.snapshot().uniquePairsByChannel())
                .containsEntry(BenchmarkDispatchFence.PairChannel.SEARCH, 2L);
        assertThat(BenchmarkDispatchFence.snapshot().exhaustedAnalysisLimits())
                .contains(BenchmarkDispatchFence.AnalysisLimit.SEARCH_UNIQUE_PAIR);
        assertThatThrownBy(() -> BenchmarkDispatchFence.admitAnalysis(search("candidate:d")))
                .isInstanceOf(BenchmarkDispatchFence.BenchmarkDispatchDeferredException.class)
                .hasMessageContaining("SEARCH_UNIQUE_PAIR_LIMIT");
        assertThat(BenchmarkDispatchFence.snapshot().closed()).isFalse();
    }

    @Test
    void reservedChannelsAndReviewsRemainAdmissibleAfterSearchOverflow() {
        BenchmarkDispatchFence.configure(limits(10, 6, 10, 2, 1, 1));
        freeze("candidate:a", "candidate:b", "candidate:c", "candidate:d", "candidate:p", "open:o");

        BenchmarkDispatchFence.admitAnalysis(search("candidate:a"));
        BenchmarkDispatchFence.admitAnalysis(search("candidate:b"));
        assertThatThrownBy(() -> BenchmarkDispatchFence.admitAnalysis(search("candidate:c")))
                .isInstanceOf(BenchmarkDispatchFence.BenchmarkDispatchDeferredException.class);
        BenchmarkDispatchFence.admitAnalysis(Map.of("candidate:p", BenchmarkDispatchFence.PairChannel.PROPOSITION));
        BenchmarkDispatchFence.admitAnalysis(Map.of("open:o", BenchmarkDispatchFence.PairChannel.OPEN_ENDPOINT));
        BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.REVIEW, 0);

        assertThat(BenchmarkDispatchFence.snapshot().uniquePairsByChannel())
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        BenchmarkDispatchFence.PairChannel.SEARCH,
                        2L,
                        BenchmarkDispatchFence.PairChannel.PROPOSITION,
                        1L,
                        BenchmarkDispatchFence.PairChannel.OPEN_ENDPOINT,
                        1L));
        assertThat(BenchmarkDispatchFence.snapshot().calls()).isEqualTo(5);
        assertThat(BenchmarkDispatchFence.snapshot().closed()).isFalse();
    }

    @Test
    void returnsOnlyUnusedFrozenChannelReserveBeforePaidDispatch() {
        BenchmarkDispatchFence.configure(limits(20, 10, 20, 6, 2, 2));
        BenchmarkDispatchFence.pausePaidAnalysis();
        BenchmarkDispatchFence.freezeAnalysisManifest(Map.of(
                "candidate:a", BenchmarkDispatchFence.PairChannel.SEARCH,
                "candidate:b", BenchmarkDispatchFence.PairChannel.SEARCH,
                "candidate:c", BenchmarkDispatchFence.PairChannel.SEARCH,
                "candidate:d", BenchmarkDispatchFence.PairChannel.SEARCH,
                "candidate:e", BenchmarkDispatchFence.PairChannel.SEARCH,
                "candidate:f", BenchmarkDispatchFence.PairChannel.SEARCH,
                "candidate:g", BenchmarkDispatchFence.PairChannel.SEARCH,
                "candidate:p", BenchmarkDispatchFence.PairChannel.PROPOSITION,
                "open:o1", BenchmarkDispatchFence.PairChannel.OPEN_ENDPOINT,
                "open:o2", BenchmarkDispatchFence.PairChannel.OPEN_ENDPOINT));

        var released = BenchmarkDispatchFence.releaseUnusedReservations();
        BenchmarkDispatchFence.openPaidAnalysis();
        for (var key : List.of(
                "candidate:a",
                "candidate:b",
                "candidate:c",
                "candidate:d",
                "candidate:e",
                "candidate:f",
                "candidate:g")) {
            BenchmarkDispatchFence.admitAnalysis(search(key));
        }
        BenchmarkDispatchFence.admitAnalysis(Map.of("candidate:p", BenchmarkDispatchFence.PairChannel.PROPOSITION));
        BenchmarkDispatchFence.admitAnalysis(Map.of("open:o1", BenchmarkDispatchFence.PairChannel.OPEN_ENDPOINT));
        BenchmarkDispatchFence.admitAnalysis(Map.of("open:o2", BenchmarkDispatchFence.PairChannel.OPEN_ENDPOINT));

        assertThat(released).isEqualTo(new BenchmarkDispatchFence.ReservationRelease(1, 0, 7, 1, 2));
        assertThat(BenchmarkDispatchFence.snapshot()).satisfies(snapshot -> {
            assertThat(snapshot.uniqueAnalysisPairs()).isEqualTo(10);
            assertThat(snapshot.effectiveMaxSearchUniquePairs()).isEqualTo(7);
            assertThat(snapshot.releasedPropositionUniquePairs()).isEqualTo(1);
            assertThat(snapshot.releasedOpenEndpointUniquePairs()).isZero();
        });
    }

    @Test
    void channelAwareManifestRejectsAChangedDispatchChannel() {
        BenchmarkDispatchFence.configure(limits(10, 4, 10, 2, 1, 1));
        BenchmarkDispatchFence.pausePaidAnalysis();
        BenchmarkDispatchFence.freezeAnalysisManifest(
                Map.of("candidate:p", BenchmarkDispatchFence.PairChannel.PROPOSITION));
        BenchmarkDispatchFence.releaseUnusedReservations();
        BenchmarkDispatchFence.openPaidAnalysis();

        assertThatThrownBy(() -> BenchmarkDispatchFence.admitAnalysis(search("candidate:p")))
                .isInstanceOf(BenchmarkDispatchFence.BenchmarkDispatchClosedException.class)
                .hasMessageContaining("CANDIDATE_CHANNEL_DRIFT");
    }

    @Test
    void consumingReservedCapacityUnlocksTheSameAmountForMixedChunks() {
        BenchmarkDispatchFence.configure(limits(20, 10, 20, 7, 3, 0));
        freeze(
                "candidate:a",
                "candidate:b",
                "candidate:c",
                "candidate:d",
                "candidate:e",
                "candidate:f",
                "candidate:g",
                "candidate:h",
                "candidate:p1",
                "candidate:p2");
        BenchmarkDispatchFence.admitAnalysis(Map.of(
                "candidate:a", BenchmarkDispatchFence.PairChannel.SEARCH,
                "candidate:b", BenchmarkDispatchFence.PairChannel.SEARCH,
                "candidate:c", BenchmarkDispatchFence.PairChannel.SEARCH,
                "candidate:d", BenchmarkDispatchFence.PairChannel.SEARCH,
                "candidate:e", BenchmarkDispatchFence.PairChannel.SEARCH,
                "candidate:f", BenchmarkDispatchFence.PairChannel.SEARCH,
                "candidate:g", BenchmarkDispatchFence.PairChannel.SEARCH));

        var selection = BenchmarkDispatchFence.selectAnalysisChunks(List.of(new BenchmarkDispatchFence.AnalysisChunk(
                "mixed",
                Map.of(
                        "candidate:p1", BenchmarkDispatchFence.PairChannel.PROPOSITION,
                        "candidate:p2", BenchmarkDispatchFence.PairChannel.PROPOSITION,
                        "candidate:h", BenchmarkDispatchFence.PairChannel.OPEN_ENDPOINT))));

        assertThat(selection.admittedChunkKeys()).containsExactly("mixed");
        assertThat(selection.deferredReasons()).isEmpty();
    }

    @Test
    void closingAlsoClosesThePaidAnalysisStage() {
        BenchmarkDispatchFence.configure(limits(10, 4, 10, 2, 1, 1));
        freeze("candidate:a");

        BenchmarkDispatchFence.close();

        assertThat(BenchmarkDispatchFence.snapshot()).satisfies(snapshot -> {
            assertThat(snapshot.closed()).isTrue();
            assertThat(snapshot.paidAnalysisOpen()).isFalse();
            assertThat(snapshot.paidReviewOpen()).isFalse();
        });
    }

    @Test
    void blocksTheFirstOverflowChunkAndStillAdmitsReservedChannels() {
        BenchmarkDispatchFence.configure(limits(10, 8, 10, 3, 1, 1));
        freeze(
                "candidate:used-a",
                "candidate:used-b",
                "candidate:large-a",
                "candidate:large-b",
                "candidate:small",
                "candidate:p");
        BenchmarkDispatchFence.admitAnalysis(Map.of(
                "candidate:used-a", BenchmarkDispatchFence.PairChannel.SEARCH,
                "candidate:used-b", BenchmarkDispatchFence.PairChannel.SEARCH));

        var selection = BenchmarkDispatchFence.selectAnalysisChunks(List.of(
                new BenchmarkDispatchFence.AnalysisChunk(
                        "large",
                        Map.of(
                                "candidate:large-a", BenchmarkDispatchFence.PairChannel.SEARCH,
                                "candidate:large-b", BenchmarkDispatchFence.PairChannel.SEARCH)),
                new BenchmarkDispatchFence.AnalysisChunk("small", search("candidate:small")),
                new BenchmarkDispatchFence.AnalysisChunk(
                        "proposition", Map.of("candidate:p", BenchmarkDispatchFence.PairChannel.PROPOSITION))));

        assertThat(selection.admittedChunkKeys()).containsExactly("proposition");
        assertThat(selection.deferredReasons())
                .containsEntry("large", "SEARCH_UNIQUE_PAIR_LIMIT")
                .containsEntry("small", "SEARCH_UNIQUE_PAIR_LIMIT");
        assertThat(BenchmarkDispatchFence.snapshot().uniqueAnalysisPairs()).isEqualTo(2);

        BenchmarkDispatchFence.admitAnalysis(Map.of("candidate:p", BenchmarkDispatchFence.PairChannel.PROPOSITION));
        assertThat(BenchmarkDispatchFence.snapshot().uniqueAnalysisPairs()).isEqualTo(3);
    }

    @Test
    void refusesUnfrozenWorkBeforeProviderDispatch() {
        BenchmarkDispatchFence.configure(limits(10, 4, 10, 2, 1, 1));
        freeze("candidate:a");

        assertThatThrownBy(() -> BenchmarkDispatchFence.admitAnalysis(search("candidate:new")))
                .hasMessageContaining("CANDIDATE_MANIFEST_DRIFT");
        assertThat(BenchmarkDispatchFence.snapshot().calls()).isZero();
    }

    @Test
    void paidAnalysisCannotOpenBeforeManifestFreeze() {
        BenchmarkDispatchFence.configure(limits(10, 4, 10, 2, 1, 1));
        BenchmarkDispatchFence.pausePaidAnalysis();

        assertThatThrownBy(BenchmarkDispatchFence::openPaidAnalysis)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("manifest");
        assertThat(BenchmarkDispatchFence.stageOpen(BenchmarkDispatchFence.Stage.EXTRACTION))
                .isTrue();
        assertThat(BenchmarkDispatchFence.stageOpen(BenchmarkDispatchFence.Stage.ANALYSIS))
                .isFalse();
    }

    @Test
    void reportedTokenOverageClosesEveryLaterCall() {
        BenchmarkDispatchFence.configure(new BenchmarkDispatchFence.Limits(10, 10, 20, 10, 0, 0, 5, 5));
        BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.EXTRACTION, 0);

        BenchmarkDispatchFence.recordUsage(6, 1);

        assertThat(BenchmarkDispatchFence.snapshot().stopReason()).isEqualTo("INPUT_TOKEN_LIMIT");
        assertThatThrownBy(() -> BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.EMBEDDING, 0))
                .isInstanceOf(BenchmarkDispatchFence.BenchmarkDispatchClosedException.class);
    }

    private static void freeze(String... keys) {
        BenchmarkDispatchFence.pausePaidAnalysis();
        BenchmarkDispatchFence.freezeAnalysisManifest(Set.of(keys));
        BenchmarkDispatchFence.openPaidAnalysis();
    }

    private static Map<String, BenchmarkDispatchFence.PairChannel> search(String key) {
        return Map.of(key, BenchmarkDispatchFence.PairChannel.SEARCH);
    }

    private static BenchmarkDispatchFence.Limits limits(
            long calls, long unique, long attempts, long search, long propositionReserve, long openReserve) {
        return new BenchmarkDispatchFence.Limits(
                calls, unique, attempts, search, propositionReserve, openReserve, 100, 50);
    }
}
