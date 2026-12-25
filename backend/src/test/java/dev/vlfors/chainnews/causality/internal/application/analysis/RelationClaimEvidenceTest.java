package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisContextProvider;
import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.READY;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.claimed;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.contexts;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.group;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.id;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.planner;
import static org.assertj.core.api.Assertions.assertThat;

class RelationClaimEvidenceTest {
    private final AnalysisSettings settings = CausalFixtures.settings();
    private final UUID target = id(1);
    private final UUID claimedSource = id(11);
    private final UUID otherSource = id(12);

    @Test
    void claimJoinsOnlyItsPairAndChangesFingerprintsOnlyWhenPresent() {
        var group = claimed(group(target, 1, claimedSource, otherSource), READY);
        var ctx = contexts(target, claimedSource, otherSource);

        var without = planner(settings).plan(group, ctx).chunks().getFirst();
        var empty = planner(settings).plan(group, ctx, Map.of()).chunks().getFirst();
        var withChunks = planner(settings).plan(group, ctx, claims()).chunks();
        var withClaim = chunkFor(withChunks, claimedSource);
        var withoutClaim = chunkFor(withChunks, otherSource);

        assertThat(empty.groupInputFingerprint()).isEqualTo(without.groupInputFingerprint());
        assertThat(withClaim.groupInputFingerprint()).isNotEqualTo(without.groupInputFingerprint());
        assertThat(withClaim.contextFingerprint()).isNotEqualTo(without.contextFingerprint());
        assertThat(withClaim.pairs().getFirst().sourceSelected())
                .extracting(EvidenceItem::kind)
                .containsExactly(EvidenceItem.MENTION, EvidenceItem.RELATION_CLAIM);
        assertThat(withoutClaim.pairs().getFirst().sourceSelected())
                .extracting(EvidenceItem::kind)
                .containsExactly(EvidenceItem.MENTION);
        assertThat(withChunks).hasSize(2);
    }

    @Test
    void onlyThePairWhoseEventsTheClaimJoinsMayCiteIt() {
        var chunks = planner(settings)
                .plan(
                        claimed(group(target, 1, claimedSource, otherSource), READY),
                        contexts(target, claimedSource, otherSource),
                        claims())
                .chunks();
        var exact = chunkFor(chunks, claimedSource);
        var search = chunkFor(chunks, otherSource);
        // Defensive mixed input: pair-local evidence and priority must still remain isolated.
        var chunk =
                exact.withPairs(List.of(exact.pairs().getFirst(), search.pairs().getFirst()));
        var batch = PreparedBatch.prepare(
                UUID.randomUUID(),
                ModelRoute.STANDARD,
                List.of(chunk),
                false,
                "llm-causal-batch@test",
                "test-estimator",
                1000,
                1000);
        var input = batch.input().groups().getFirst();
        var claimItem = batch.input().evidence().stream()
                .filter(AnalysisBatchInput.CatalogEvidence::relationClaim)
                .findFirst()
                .orElseThrow();
        var claimedPair = input.pairs().get(0);
        var otherPair = input.pairs().get(1);

        assertThat(claimItem.causeEventRef()).isEqualTo(claimedPair.sourceEventRef());
        assertThat(claimItem.effectEventRef()).isEqualTo(input.targetEventRef());
        assertThat(claimItem.statement()).isEqualTo("The hack triggered the outflow.");
        assertThat(claimItem.claimKind()).isEqualTo("EXPLICIT");
        assertThat(claimItem.mechanism()).isEqualTo("liquidity left the affected market");
        assertThat(batch.input().dispatchPairWork())
                .containsEntry(
                        "candidate:" + batch.refs().get(claimedPair.ref()),
                        AnalysisBatchInput.DispatchChannel.PROPOSITION)
                .containsEntry(
                        "candidate:" + batch.refs().get(otherPair.ref()), AnalysisBatchInput.DispatchChannel.SEARCH);

        var output = new AnalysisBatchOutput(
                List.of(new AnalysisBatchOutput.OutputGroup(
                        input.ref(),
                        List.of(
                                new AnalysisBatchOutput.OutputPair(
                                        claimedPair.ref(), CausalFixtures.supported(claimItem.ref())),
                                new AnalysisBatchOutput.OutputPair(
                                        otherPair.ref(), CausalFixtures.supported(claimItem.ref()))),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of())),
                List.of(),
                new ProviderCall(
                        "fake",
                        "fake",
                        ModelRoute.STANDARD,
                        1,
                        1,
                        0L,
                        1,
                        "stop",
                        "a".repeat(64),
                        "b".repeat(64),
                        false,
                        "{}"));

        var report = new BatchResultValidator(settings)
                .validate(batch, output)
                .groups()
                .values()
                .iterator()
                .next();

        assertThat(report.valid()).containsOnlyKeys(UUID.fromString(batch.refs().get(claimedPair.ref())));
        assertThat(report.valid()
                        .values()
                        .iterator()
                        .next()
                        .evidenceLinks()
                        .getFirst()
                        .evidenceId())
                .isEqualTo(claim().evidenceId());
        assertThat(report.invalid().get(UUID.fromString(batch.refs().get(otherPair.ref()))))
                .contains("UNKNOWN_EVIDENCE");
    }

    private Map<CausalAnalysisContextProvider.Pair, List<EvidenceItem>> claims() {
        return Map.of(new CausalAnalysisContextProvider.Pair(claimedSource, target), List.of(claim()));
    }

    private static PlannedGroup chunkFor(List<PlannedGroup> chunks, UUID source) {
        return chunks.stream()
                .filter(chunk -> chunk.pairs().stream()
                        .anyMatch(pair -> pair.sourceFacts().eventId().equals(source)))
                .findFirst()
                .orElseThrow();
    }

    private EvidenceItem claim() {
        return new EvidenceItem(
                claimedSource,
                UUID.nameUUIDFromBytes("cause-mention".getBytes()),
                UUID.nameUUIDFromBytes("article".getBytes()),
                "coindesk",
                READY,
                "en",
                "The hack triggered the outflow.",
                CausalFingerprint.sha256("claim-provenance"),
                new EvidenceItem.Claim(
                        UUID.nameUUIDFromBytes("claim".getBytes()),
                        claimedSource,
                        target,
                        "EXPLICIT",
                        "triggered",
                        "AUTHOR",
                        null,
                        false,
                        "liquidity left the affected market"));
    }
}
