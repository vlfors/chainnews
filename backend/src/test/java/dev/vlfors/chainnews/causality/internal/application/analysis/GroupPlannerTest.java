package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisContextProvider;
import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;
import dev.vlfors.chainnews.causality.internal.domain.GroupPair;
import dev.vlfors.chainnews.causality.internal.domain.TargetAnalysisGroup;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisContextProvider.Pair;

import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.READY;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.claimed;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.contexts;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.event;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.evidence;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.found;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.group;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.id;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.planner;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.settings;
import static org.assertj.core.api.Assertions.assertThat;

class GroupPlannerTest {
    private final AnalysisSettings twoPairChunks = settings(3, 2, 64, 252);
    private final UUID target = id(900);
    private final UUID first = id(901);
    private final UUID second = id(902);
    private final UUID third = id(903);
    private final TargetAnalysisGroup group = group(target, 1, first, second, third);
    private final Map<EventVersionKey, EventContext> contexts = contexts(target, first, second, third);

    @Test
    void reDriveAndLaterChunksKeepTheBoundariesAndFingerprintsOfTheWholeGroup() {
        var full = planner(twoPairChunks).plan(claimed(group, READY), contexts).chunks();
        assertThat(full)
                .extracting(chunk ->
                        chunk.chunk().chunkIndex() + "/" + chunk.chunk().chunkCount())
                .containsExactly("0/2", "1/2");

        var onlySecond =
                planner(twoPairChunks).plan(pendingOnly(second), contexts).chunks();
        assertThat(onlySecond).singleElement().satisfies(chunk -> {
            assertThat(chunk.chunk().key()).isEqualTo(full.get(0).chunk().key());
            assertThat(chunk.groupInputFingerprint()).isEqualTo(full.get(0).groupInputFingerprint());
            assertThat(chunk.contextFingerprint()).isEqualTo(full.get(0).contextFingerprint());
            assertThat(chunk.pairs())
                    .extracting(pair -> pair.pair().sourceEventId())
                    .containsExactly(second);
            assertThat(chunk.pairs().getFirst().inputFingerprint())
                    .isEqualTo(full.get(0).pairs().get(1).inputFingerprint());
        });

        var onlyThird =
                planner(twoPairChunks).plan(pendingOnly(third), contexts).chunks();
        assertThat(onlyThird).singleElement().satisfies(chunk -> {
            assertThat(chunk.chunk().key()).isEqualTo(full.get(1).chunk().key());
            assertThat(chunk.groupInputFingerprint()).isEqualTo(full.get(1).groupInputFingerprint());
        });
    }

    @Test
    void onlyPendingPairsAreGatedOrSentWhileFinishedPairsOnlyShapeTheChunks() {
        var plan = planner(twoPairChunks).plan(pendingOnly(third), contexts);

        assertThat(plan.gated()).isEmpty();
        assertThat(plan.stale()).isEmpty();
        assertThat(plan.failed()).isEmpty();
        assertThat(plan.chunks())
                .flatExtracting(PlannedGroup::pairs)
                .extracting(pair -> pair.pair().sourceEventId())
                .containsExactly(third);
        assertThat(GroupPlanner.keys(pendingOnly(third))).hasSize(4);
    }

    @Test
    void evidenceClassesProduceSeparateChunksAndStrongPairsComeFirst() {
        var threePairBatch = settings(3, 3, 64, 252);
        var direct = relationClaim(first, target, "direct");
        var claims = Map.of(new CausalAnalysisContextProvider.Pair(first, target), List.of(direct));

        var chunks = planner(threePairBatch)
                .plan(claimed(group, READY), contexts, claims)
                .chunks();

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).pairs())
                .extracting(pair -> pair.pair().sourceEventId())
                .containsExactly(first);
        assertThat(chunks.get(0).evidencePriority())
                .isEqualTo(PlannedGroup.EvidenceClass.EXACT_RELATION_CLAIM.priority());
        assertThat(chunks.get(1).pairs())
                .extracting(pair -> pair.pair().sourceEventId())
                .containsExactly(second, third);
        assertThat(chunks.get(1).evidencePriority()).isEqualTo(PlannedGroup.EvidenceClass.SEARCH_HYPOTHESIS.priority());

        var assembly = new BatchAssembler(threePairBatch, CausalFixtures.estimator()).assemble(chunks);
        assertThat(assembly.selected())
                .as("homogeneous chunks share one provider batch when limits allow")
                .containsExactlyElementsOf(chunks);
    }

    @Test
    void pendingClaimBindingDoesNotBecomeExactEvidence() {
        var pending = relationClaim(first, target, "pending", "PENDING_TARGET", false);
        var claims = Map.of(new CausalAnalysisContextProvider.Pair(first, target), List.of(pending));

        var chunks = planner(twoPairChunks)
                .plan(claimed(group, READY), contexts, claims)
                .chunks();

        assertThat(chunks)
                .allSatisfy(chunk -> assertThat(chunk.evidencePriority())
                        .isEqualTo(PlannedGroup.EvidenceClass.SEARCH_HYPOTHESIS.priority()));
    }

    @Test
    void sharedAnchorAloneIsDeferredBeforeLuna() {
        var work = anchorOnly();
        var plan = planner(twoPairChunks).plan(work, contexts);
        assertThat(plan.chunks()).isEmpty();
        assertThat(plan.gated()).extracting(GroupPlanner.GatedPair::reason).containsExactly("NO_PAIR_SPECIFIC_SIGNAL");
        var key = new Pair(first, target);
        var withClaim = planner(twoPairChunks)
                .plan(work, contexts, Map.of(key, List.of(relationClaim(first, target, "explicit"))));
        assertThat(withClaim.gated()).isEmpty();
        assertThat(withClaim.chunks()).hasSize(1);
    }

    @Test
    void reverseClaimAloneDoesNotOpenTheForwardPair() {
        var reverse = relationClaim(target, first, "reverse");
        var claims = Map.of(new Pair(first, target), List.of(reverse));
        var blocked = planner(twoPairChunks).plan(anchorOnly(), contexts, claims);
        assertThat(blocked.chunks()).isEmpty();
        assertThat(blocked.gated())
                .extracting(GroupPlanner.GatedPair::reason)
                .containsExactly("NO_PAIR_SPECIFIC_SIGNAL");

        var withIndependentImpact = planner(twoPairChunks).plan(pendingOnly(first), contexts, claims);
        assertThat(withIndependentImpact.gated()).isEmpty();
        assertThat(withIndependentImpact.chunks())
                .flatExtracting(PlannedGroup::pairs)
                .singleElement()
                .satisfies(pair -> assertThat(pair.claims()).contains(reverse));
    }

    @Test
    void admissibleOpenOwnerSkipsCanonicalWorkWithoutPublishingADeferral() {
        var work = anchorOnly();
        var key = new Pair(first, target);
        var claims = Map.of(key, List.of(relationClaim(first, target, "forward")));
        var owned = planner(twoPairChunks).plan(work, contexts, claims, List.of(), Set.of(key));
        assertThat(owned.chunks()).isEmpty();
        assertThat(owned.gated()).isEmpty();
        assertThat(owned.failed()).isEmpty();
        assertThat(owned.stale())
                .containsExactlyEntriesOf(Map.of(work.group().pairs().getFirst().candidateId(), "OPEN_FLOW_OWNS_PAIR"));
        var reverseOwner =
                planner(twoPairChunks).plan(work, contexts, claims, List.of(), Set.of(new Pair(target, first)));
        assertThat(reverseOwner.stale()).isEmpty();
        assertThat(reverseOwner.chunks()).hasSize(1);
    }

    private ClaimedGroup anchorOnly() {
        var anchor = group.pairs().getFirst();
        var pair = new GroupPair(
                anchor.candidateId(),
                anchor.lifecycleVersion(),
                anchor.evaluationFingerprint(),
                anchor.sourceEventId(),
                anchor.rank(),
                anchor.sourceFactsVersion(),
                anchor.sourceMembershipVersion());
        var anchorOnly = new TargetAnalysisGroup(
                null,
                target,
                group.runId(),
                group.targetGeneration(),
                group.selectedSetFingerprint(),
                group.targetFactsVersion(),
                group.targetMembershipVersion(),
                List.of(pair),
                group.correlationId(),
                group.causationId());
        return claimed(anchorOnly, READY);
    }

    @Test
    void selectedTwoLegPathAddsBoundedIntermediateEvidenceWithoutBecomingAVerdict() {
        var intermediate = id(904);
        var withIntermediate = new HashMap<>(contexts);
        withIntermediate.putAll(contexts(intermediate));
        var pair = group.pairs().getFirst();
        var request = new CausalAnalysisStore.MechanismRequest(
                new EventVersionKey(pair.sourceEventId(), pair.sourceFactsVersion(), pair.sourceMembershipVersion()),
                new EventVersionKey(
                        group.targetEventId(), group.targetFactsVersion(), group.targetMembershipVersion()));
        var bridge = new CausalAnalysisStore.MechanismBridge(
                request, new EventVersionKey(intermediate, 1, 1), id(990), id(991), 3);
        var firstClaim = relationClaim(pair.sourceEventId(), intermediate, "first-leg");
        var secondClaim = relationClaim(intermediate, group.targetEventId(), "second-leg");
        var claims = Map.of(
                new CausalAnalysisContextProvider.Pair(pair.sourceEventId(), intermediate), List.of(firstClaim),
                new CausalAnalysisContextProvider.Pair(intermediate, group.targetEventId()), List.of(secondClaim));

        var plan = planner(twoPairChunks).plan(claimed(group, READY), withIntermediate, claims, List.of(bridge));
        var plannedPair = plan.chunks().getFirst().pairs().getFirst();

        assertThat(plannedPair.mechanisms()).singleElement().satisfies(path -> {
            assertThat(path.intermediateFacts().eventId()).isEqualTo(intermediate);
            assertThat(path.groundedLegCount()).isEqualTo(2);
            assertThat(path.selectedEvidence())
                    .contains(firstClaim, secondClaim)
                    .hasSize(3);
            assertThat(path.retrievalRank()).isEqualTo(3);
        });
        var batch = PreparedBatch.prepare(
                UUID.randomUUID(),
                ModelRoute.STANDARD,
                plan.chunks(),
                false,
                "llm-causal-batch@test",
                "test-estimator",
                1000,
                1000);
        var inputPair = batch.input().groups().getFirst().pairs().getFirst();
        assertThat(inputPair.mechanismCandidates()).singleElement().satisfies(path -> {
            assertThat(path.intermediateEventRef()).isNotBlank();
            assertThat(path.evidenceRefs())
                    .hasSize(3)
                    .allSatisfy(ref -> assertThat(ref).isNotBlank());
            assertThat(path.retrievalRank()).isEqualTo(3);
        });
        assertThat(batch.input().events())
                .anyMatch(event -> event.ref()
                        .equals(inputPair.mechanismCandidates().getFirst().intermediateEventRef()));
        assertThat(batch.input().evidence())
                .filteredOn(AnalysisBatchInput.CatalogEvidence::relationClaim)
                .hasSize(2)
                .allSatisfy(item -> {
                    assertThat(item.causeEventRef()).isNotBlank();
                    assertThat(item.effectEventRef()).isNotBlank();
                });
    }

    @Test
    void retrievedFactsHaveTheirOwnPriorityWithoutBecomingGroundedClaims() {
        var intermediate = id(905);
        var withIntermediate = new HashMap<>(contexts);
        withIntermediate.putAll(contexts(intermediate));
        var pair = group.pairs().getFirst();
        var request = new CausalAnalysisStore.MechanismRequest(
                new EventVersionKey(pair.sourceEventId(), pair.sourceFactsVersion(), pair.sourceMembershipVersion()),
                new EventVersionKey(
                        group.targetEventId(), group.targetFactsVersion(), group.targetMembershipVersion()));
        var bridge = new CausalAnalysisStore.MechanismBridge(
                request, new EventVersionKey(intermediate, 1, 1), id(992), id(993), 1_002);

        var plan = planner(twoPairChunks).plan(claimed(group, READY), withIntermediate, Map.of(), List.of(bridge));
        var inferred = plan.chunks().stream()
                .flatMap(chunk -> chunk.pairs().stream())
                .filter(planned -> planned.pair().candidateId().equals(pair.candidateId()))
                .findFirst()
                .orElseThrow();

        assertThat(PlannedGroup.evidenceClass(inferred, target))
                .isEqualTo(PlannedGroup.EvidenceClass.FACT_INFERENCE_PATH);
        assertThat(inferred.mechanisms())
                .singleElement()
                .satisfies(path -> assertThat(path.groundedLegCount()).isZero());
    }

    @Test
    void providerRetriesProgressivelyReduceChunkSize() {
        assertThat(GroupPlanner.retryChunkSize(6, 0)).isEqualTo(6);
        assertThat(GroupPlanner.retryChunkSize(6, 1)).isEqualTo(3);
        assertThat(GroupPlanner.retryChunkSize(6, 2)).isEqualTo(1);
        assertThat(GroupPlanner.retryChunkSize(6, 3)).isEqualTo(1);
        assertThat(GroupPlanner.retryChunkSize(6, 10)).isEqualTo(1);
    }

    @Test
    void fourLegPathReachesThePreparedInputWithEveryExactClaim() {
        var pair = group.pairs().getFirst();
        var intermediates = List.of(id(905), id(906), id(907));
        var withIntermediates = new HashMap<>(contexts);
        withIntermediates.put(
                new EventVersionKey(intermediates.get(0), 1, 1),
                found(event(intermediates.get(0), 20), List.of(evidence(intermediates.get(0), "i1"))));
        withIntermediates.put(
                new EventVersionKey(intermediates.get(1), 1, 1),
                found(event(intermediates.get(1), 40), List.of(evidence(intermediates.get(1), "i2"))));
        withIntermediates.put(
                new EventVersionKey(intermediates.get(2), 1, 1),
                found(event(intermediates.get(2), 60), List.of(evidence(intermediates.get(2), "i3"))));
        var nodes = List.of(
                pair.sourceEventId(),
                intermediates.get(0),
                intermediates.get(1),
                intermediates.get(2),
                group.targetEventId());
        var claims = new LinkedHashMap<CausalAnalysisContextProvider.Pair, List<EvidenceItem>>();
        for (int index = 1; index < nodes.size(); index++) {
            var claim = relationClaim(nodes.get(index - 1), nodes.get(index), "four-leg-" + index);
            claims.put(new CausalAnalysisContextProvider.Pair(nodes.get(index - 1), nodes.get(index)), List.of(claim));
        }
        var request = new CausalAnalysisStore.MechanismRequest(
                new EventVersionKey(pair.sourceEventId(), pair.sourceFactsVersion(), pair.sourceMembershipVersion()),
                new EventVersionKey(
                        group.targetEventId(), group.targetFactsVersion(), group.targetMembershipVersion()));
        var bridge = new CausalAnalysisStore.MechanismBridge(
                request,
                intermediates.stream().map(id -> new EventVersionKey(id, 1, 1)).toList(),
                List.of(id(980), id(981), id(982), id(983)),
                4);

        var plan = planner(twoPairChunks).plan(claimed(group, READY), withIntermediates, claims, List.of(bridge));
        var batch = PreparedBatch.prepare(
                UUID.randomUUID(),
                ModelRoute.STANDARD,
                plan.chunks(),
                false,
                "llm-causal-batch@test",
                "test-estimator",
                1000,
                1000);
        var path = batch.input()
                .groups()
                .getFirst()
                .pairs()
                .getFirst()
                .mechanismCandidates()
                .getFirst();

        assertThat(path.intermediateEventRefs()).hasSize(3);
        assertThat(batch.input().evidence())
                .filteredOn(AnalysisBatchInput.CatalogEvidence::relationClaim)
                .hasSize(4);
    }

    @Test
    void impossiblePathIsRemovedBeforeTheEightPathPromptCap() {
        var pair = group.pairs().getFirst();
        var request = new CausalAnalysisStore.MechanismRequest(
                new EventVersionKey(pair.sourceEventId(), pair.sourceFactsVersion(), pair.sourceMembershipVersion()),
                new EventVersionKey(
                        group.targetEventId(), group.targetFactsVersion(), group.targetMembershipVersion()));
        var withIntermediates = new HashMap<>(contexts);
        var bridges = new ArrayList<CausalAnalysisStore.MechanismBridge>();
        for (int index = 0; index < 10; index++) {
            var intermediate = id(920 + index);
            var day = index == 0 ? 200 : 20 + index;
            withIntermediates.put(
                    new EventVersionKey(intermediate, 1, 1),
                    found(event(intermediate, day), List.of(evidence(intermediate, "source-" + index))));
            bridges.add(new CausalAnalysisStore.MechanismBridge(
                    request,
                    new EventVersionKey(intermediate, 1, 1),
                    id(960 + index * 2),
                    id(961 + index * 2),
                    index + 1));
        }

        var plan = planner(twoPairChunks).plan(claimed(group, READY), withIntermediates, Map.of(), bridges);
        var mechanisms = plan.chunks().getFirst().pairs().getFirst().mechanisms();

        assertThat(mechanisms)
                .hasSize(8)
                .extracting(PlannedGroup.PlannedMechanism::retrievalRank)
                .containsExactly(2, 3, 4, 5, 6, 7, 8, 9);
    }

    private ClaimedGroup pendingOnly(UUID... sources) {
        var wanted = Set.of(sources);
        var all = claimed(group, READY);
        var pending = new LinkedHashMap<UUID, ClaimedGroup.PairWork>();
        group.pairs().stream()
                .filter(pair -> wanted.contains(pair.sourceEventId()))
                .forEach(pair ->
                        pending.put(pair.candidateId(), all.pendingPairs().get(pair.candidateId())));
        return new ClaimedGroup(group, all.origin(), all.readyAt(), all.attempts(), pending);
    }

    private static EvidenceItem relationClaim(UUID cause, UUID effect, String key) {
        return relationClaim(cause, effect, key, "BOUND", true);
    }

    private static EvidenceItem relationClaim(
            UUID cause, UUID effect, String key, String bindingState, boolean canonicalEvidence) {
        return new EvidenceItem(
                cause,
                UUID.randomUUID(),
                UUID.randomUUID(),
                "publisher",
                READY,
                "en",
                "grounded " + key,
                CausalFingerprint.sha256(key),
                new EvidenceItem.Claim(
                        UUID.randomUUID(),
                        cause,
                        effect,
                        "PROPOSITION",
                        "because",
                        "AUTHOR",
                        null,
                        false,
                        key,
                        2,
                        true,
                        "SUPPORTS",
                        bindingState,
                        canonicalEvidence),
                new EvidenceItem.Provenance(
                        evidence(cause, key).provenance().contentHash(),
                        0,
                        key.length(),
                        evidence(cause, key).provenance().quoteHash()));
    }
}
