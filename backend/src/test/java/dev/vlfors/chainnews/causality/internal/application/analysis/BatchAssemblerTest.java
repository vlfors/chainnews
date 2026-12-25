package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;
import dev.vlfors.chainnews.causality.internal.domain.GroupPair;
import dev.vlfors.chainnews.causality.internal.domain.TargetAnalysisGroup;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.READY;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.contexts;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.group;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.id;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.plan;
import static org.assertj.core.api.Assertions.assertThat;

class BatchAssemblerTest {
    @Test
    void exactClaimRunsBeforeSearchHypothesisRegardlessOfAge() {
        var settings = CausalFixtures.settings(2, 60, 64, 252);
        var weak = plan(settings, group(id(1), 1, id(11)), READY, contexts(id(1), id(11)));
        var strong =
                withDirectClaim(plan(settings, group(id(2), 1, id(21)), READY.plusSeconds(1), contexts(id(2), id(21))));

        var evidenceFirst = new BatchAssembler(settings, CausalFixtures.estimator()).assemble(List.of(weak, strong));
        assertThat(evidenceFirst.selected()).containsExactly(strong, weak);

        var veryOldWeak = new PlannedGroup(
                weak.chunk(),
                weak.origin(),
                READY.minus(Duration.ofDays(4)),
                weak.route(),
                weak.targetFacts(),
                weak.targetEvidence(),
                weak.targetSelected(),
                weak.pairs(),
                weak.contextFingerprint(),
                weak.groupInputFingerprint(),
                weak.unusedNextTierEvidence(),
                weak.qualityHints());
        var aged = new BatchAssembler(settings, CausalFixtures.estimator()).assemble(List.of(veryOldWeak, strong));
        assertThat(aged.selected()).containsExactly(strong, veryOldWeak);
    }

    @Test
    void mixedChunkCannotBorrowThePriorityOfItsStrongestPair() {
        var settings = CausalFixtures.settings(2, 60, 64, 252);
        var mixed = withDirectClaimOnFirst(
                plan(settings, group(id(3), 1, id(31), id(32)), READY, contexts(id(3), id(31), id(32))));
        var exact =
                withDirectClaim(plan(settings, group(id(4), 1, id(41)), READY.plusSeconds(1), contexts(id(4), id(41))));

        assertThat(mixed.evidencePriority()).isEqualTo(PlannedGroup.EvidenceClass.SEARCH_HYPOTHESIS.priority());
        assertThat(new BatchAssembler(settings, CausalFixtures.estimator())
                        .assemble(List.of(mixed, exact))
                        .selected())
                .containsExactly(exact, mixed);
    }

    @Test
    void freeClaimLookaheadIsFourPlanningWindows() {
        assertThat(AnalyzeCausalBatch.priorityLookahead(32)).isEqualTo(128);
        assertThat(AnalyzeCausalBatch.priorityLookahead(Integer.MAX_VALUE)).isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    void oldestGroupSeedsAndSharedContextIsPreferredOverAnOlderDisjointGroup() {
        var settings = CausalFixtures.settings(2, 60, 64, 252);
        var t1 = plan(settings, group(id(1), 1, id(11), id(12)), READY, contexts(id(1), id(11), id(12)));
        var t2 = plan(settings, group(id(2), 1, id(21), id(22)), READY.plusSeconds(1), contexts(id(2), id(21), id(22)));
        var t3 = plan(settings, group(id(3), 1, id(11), id(12)), READY.plusSeconds(2), contexts(id(3), id(11), id(12)));

        var assembly = new BatchAssembler(settings, CausalFixtures.estimator()).assemble(List.of(t3, t2, t1));

        assertThat(assembly.selected()).containsExactly(t1, t3);
        assertThat(assembly.released()).containsExactly(t2);
    }

    @Test
    void allHardLimitsCloseTheBatchAndOneTargetAppearsOnce() {
        var t1 = group(id(1), 1, id(11), id(12));
        var t2 = group(id(2), 1, id(21), id(22));
        var ctx = new HashMap<>(contexts(id(1), id(11), id(12)));
        ctx.putAll(contexts(id(2), id(21), id(22)));
        var pairLimited = CausalFixtures.settings(3, 3, 64, 252);
        var first = plan(pairLimited, t1, READY, ctx);
        var second = plan(pairLimited, t2, READY.plusSeconds(1), ctx);
        assertThat(new BatchAssembler(pairLimited, CausalFixtures.estimator())
                        .assemble(List.of(first, second))
                        .selected())
                .containsExactly(first);

        var eventLimited = CausalFixtures.settings(3, 60, 5, 252);
        assertThat(new BatchAssembler(eventLimited, CausalFixtures.estimator())
                        .assemble(List.of(plan(eventLimited, t1, READY, ctx), plan(eventLimited, t2, READY, ctx)))
                        .selected())
                .hasSize(1);

        var settings = CausalFixtures.settings();
        var newerGeneration = plan(settings, group(id(1), 2, id(11), id(12)), READY.plusSeconds(5), ctx);
        assertThat(new BatchAssembler(settings, CausalFixtures.estimator())
                        .assemble(List.of(plan(settings, t1, READY, ctx), newerGeneration))
                        .selected())
                .hasSize(1);
    }

    @Test
    void groupInputFingerprintIgnoresNeighboursRunAndLifecycle() {
        var settings = CausalFixtures.settings();
        var ctx = contexts(id(1), id(11));
        var original = plan(settings, group(id(1), 1, id(11)), READY, ctx);
        var newRun = plan(settings, group(id(1), 7, id(11)), READY.plusSeconds(60), ctx);

        // Same composition and context in another run: only the set fingerprint differs by construction.
        assertThat(original.groupInputFingerprint()).isNotEqualTo(newRun.groupInputFingerprint());
        var sameSet = new TargetAnalysisGroup(
                null,
                id(1),
                id(999),
                9,
                original.chunk().group().selectedSetFingerprint(),
                1,
                1,
                original.chunk().group().pairs().stream()
                        .map(pair -> new GroupPair(
                                id(5000),
                                4,
                                pair.evaluationFingerprint(),
                                pair.sourceEventId(),
                                pair.rank(),
                                1,
                                1,
                                pair.impactExposure()))
                        .toList(),
                id(1),
                id(1));
        assertThat(plan(settings, sameSet, READY, ctx).groupInputFingerprint())
                .isEqualTo(original.groupInputFingerprint());
    }

    private static PlannedGroup withDirectClaim(PlannedGroup group) {
        var pair = group.pairs().getFirst();
        var claim = new EvidenceItem(
                pair.sourceFacts().eventId(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "publisher",
                READY,
                "en",
                "source caused target",
                "a".repeat(64),
                new EvidenceItem.Claim(
                        UUID.randomUUID(),
                        pair.sourceFacts().eventId(),
                        group.targetFacts().eventId(),
                        "PROPOSITION",
                        "because",
                        "AUTHOR",
                        null,
                        false,
                        null,
                        2,
                        true,
                        "SUPPORTS"));
        var updated = new PlannedGroup.PlannedPair(
                pair.pair(),
                pair.sourceFacts(),
                pair.sourceEvidence(),
                pair.sourceSelected(),
                pair.temporal(),
                pair.inputFingerprint(),
                List.of(claim),
                pair.mechanisms());
        return group.withPairs(List.of(updated));
    }

    private static PlannedGroup withDirectClaimOnFirst(PlannedGroup group) {
        var strong = withDirectClaim(group).pairs().getFirst();
        var pairs = new ArrayList<>(group.pairs());
        pairs.set(0, strong);
        return group.withPairs(pairs);
    }
}
