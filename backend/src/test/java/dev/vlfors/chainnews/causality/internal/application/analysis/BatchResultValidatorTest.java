package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceLink;
import dev.vlfors.chainnews.causality.internal.domain.MechanismStep;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisStore;

import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.READY;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.contexts;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.group;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.id;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.plan;
import static org.assertj.core.api.Assertions.assertThat;

class BatchResultValidatorTest {
    private final AnalysisSettings settings = CausalFixtures.settings();

    @Test
    void sharedEventsAndEvidenceAreSerializedOnceAndRefsHideIds() {
        var batch = batch();
        assertThat(batch.input().events()).hasSize(4);
        assertThat(batch.input().evidence()).hasSize(4);
        assertThat(batch.input().groups())
                .extracting(AnalysisBatchInput.InputGroup::ref)
                .containsExactly("g1", "g2");
        assertThat(batch.input().toString()).doesNotContain(id(11).toString());
    }

    @Test
    void validEnvelopeKeepsValidPairsAndFlagsMixedEvidenceAndMissingCandidates() {
        var batch = batch();
        var g1 = batch.input().groups().get(0);
        var g2 = batch.input().groups().get(1);
        var foreignEvidence = evidenceRef(batch, g2.targetEventRef());
        var output = output(List.of(
                new AnalysisBatchOutput.OutputGroup(
                        g1.ref(),
                        List.of(
                                pair(
                                        batch,
                                        g1,
                                        g1.pairs().get(0),
                                        evidenceRef(batch, g1.pairs().get(0).sourceEventRef())),
                                pair(batch, g1, g1.pairs().get(1), foreignEvidence)),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of()),
                new AnalysisBatchOutput.OutputGroup(g2.ref(), List.of(), List.of(), List.of(), List.of(), List.of())));

        var report = new BatchResultValidator(settings).validate(batch, output);

        assertThat(report.envelopeValid()).isTrue();
        var first = report.groups().get(batch.groups().get(0).chunk().key());
        assertThat(first.valid()).hasSize(1);
        assertThat(first.invalid().values())
                .singleElement()
                .satisfies(codes -> assertThat(codes).contains("UNKNOWN_EVIDENCE"));
        var second = report.groups().get(batch.groups().get(1).chunk().key());
        assertThat(second.invalid().values())
                .allSatisfy(codes -> assertThat(codes).containsExactly("MISSING_CANDIDATE"));
        var canonical =
                first.valid().values().iterator().next().supporting().getFirst().evidenceId();
        assertThat(canonical).matches("[0-9a-f]{64}");
    }

    @Test
    void duplicatedCoverageReDrivesOnlyThatCandidateOrGroupInsteadOfRejectingTheBatch() {
        var batch = batch();
        var g1 = batch.input().groups().get(0);
        var g2 = batch.input().groups().get(1);
        var repeated = g1.pairs().getFirst();
        var evidence = evidenceRef(batch, g1.targetEventRef());
        var duplicatedPair = output(List.of(new AnalysisBatchOutput.OutputGroup(
                g1.ref(),
                List.of(pair(batch, g1, repeated, evidence), pair(batch, g1, repeated, evidence)),
                List.of(),
                List.of(),
                List.of(),
                List.of())));

        var report = new BatchResultValidator(settings).validate(batch, duplicatedPair);

        assertThat(report.envelopeValid()).isTrue();
        var first = report.groups().get(batch.groups().get(0).chunk().key());
        assertThat(first.invalid())
                .containsEntry(UUID.fromString(batch.refs().get(repeated.ref())), List.of("DUPLICATE_CANDIDATE"));
        var second = report.groups().get(batch.groups().get(1).chunk().key());
        assertThat(second.invalid().values())
                .allSatisfy(codes -> assertThat(codes).containsExactly("MISSING_GROUP"));

        var duplicatedGroup = output(List.of(
                new AnalysisBatchOutput.OutputGroup(g2.ref(), List.of(), List.of(), List.of(), List.of(), List.of()),
                new AnalysisBatchOutput.OutputGroup(g2.ref(), List.of(), List.of(), List.of(), List.of(), List.of())));
        var groupReport = new BatchResultValidator(settings).validate(batch, duplicatedGroup);
        assertThat(groupReport.envelopeValid()).isTrue();
        assertThat(groupReport
                        .groups()
                        .get(batch.groups().get(1).chunk().key())
                        .invalid()
                        .values())
                .allSatisfy(codes -> assertThat(codes).containsExactly("DUPLICATE_GROUP"));
    }

    @Test
    void candidateMovedToAnotherGroupRejectsTheEnvelope() {
        var batch = batch();
        var g1 = batch.input().groups().get(0);
        var g2 = batch.input().groups().get(1);
        var moved = output(List.of(new AnalysisBatchOutput.OutputGroup(
                g2.ref(),
                List.of(pair(batch, g1, g1.pairs().getFirst(), evidenceRef(batch, g1.targetEventRef()))),
                List.of(),
                List.of(),
                List.of(),
                List.of())));
        assertThat(new BatchResultValidator(settings).validate(batch, moved).envelopeErrors())
                .containsExactly("CANDIDATE_OUTSIDE_GROUP");

        var foreignRanking = output(List.of(new AnalysisBatchOutput.OutputGroup(
                g1.ref(), List.of(), List.of(g2.pairs().getFirst().ref()), List.of(), List.of(), List.of())));
        var report = new BatchResultValidator(settings).validate(batch, foreignRanking);
        assertThat(report.groups().get(batch.groups().get(0).chunk().key()).groupErrors())
                .contains("GROUP_RANKING_INVALID");
    }

    @Test
    void invalidOptionalGroupSummaryDoesNotRedriveValidPairs() {
        var batch = batch();
        var g1 = batch.input().groups().getFirst();
        var evidence = evidenceRef(batch, g1.targetEventRef());
        var output = output(List.of(new AnalysisBatchOutput.OutputGroup(
                g1.ref(),
                g1.pairs().stream().map(pair -> pair(batch, g1, pair, evidence)).toList(),
                List.of(),
                List.of(),
                List.of(List.of(g1.pairs().getFirst().ref())),
                List.of())));

        var validation = new BatchResultValidator(settings)
                .validate(batch, output)
                .groups()
                .get(batch.groups().getFirst().chunk().key());

        assertThat(validation.valid()).hasSize(g1.pairs().size());
        assertThat(validation.invalid()).isEmpty();
        assertThat(validation.groupResult()).isNull();
        assertThat(validation.groupErrors()).containsExactly("JOINT_INFLUENCE_INVALID");
    }

    @Test
    void qualityGateFlagsUnsupportedPlausibleChainAndHiddenConflict() {
        var gate = new AnalysisQualityGate(settings);
        var hypothetical = new CausalAssessment(
                CausalAssessment.RelationType.CONTRIBUTES_TO,
                CausalAssessment.Conclusion.SUPPORTED,
                List.of(),
                0.9,
                List.of(new MechanismStep(
                        1, "SOURCE", "TARGET", "change", List.of(), MechanismStep.Support.HYPOTHETICAL, List.of())),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of("u"),
                "r");
        assertThat(gate.evaluate(List.of(hypothetical), false, false))
                .containsExactly("HYPOTHETICAL_HIGH_CONFIDENCE", "SUPPORTED_WITHOUT_EVIDENCE_BACKED_STEP");
        var conflict = new CausalAssessment(
                null,
                CausalAssessment.Conclusion.UNDETERMINED,
                List.of(),
                0.2,
                List.of(),
                List.of(link("e1", EvidenceLink.Position.SUPPORTS), link("e2", EvidenceLink.Position.CONTRADICTS)),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                "r");
        assertThat(gate.evaluate(List.of(conflict), true, true)).containsExactly("HIDDEN_CONFLICT", "SCHEMA_REPAIRED");
    }

    @Test
    void intermediateEvidenceIsAllowedOnlyForThePairThatCarriesItsPath() {
        var target = id(21);
        var source = id(22);
        var intermediate = id(23);
        var targetGroup = group(target, 1, source);
        var ctx = new HashMap<>(contexts(target, source, intermediate));
        var request = new CausalAnalysisStore.MechanismRequest(
                new EventVersionKey(source, 1, 1), new EventVersionKey(target, 1, 1));
        var bridge = new CausalAnalysisStore.MechanismBridge(
                request, new EventVersionKey(intermediate, 1, 1), id(24), id(25), 2);
        var planned = CausalFixtures.planner(settings)
                .plan(CausalFixtures.claimed(targetGroup, READY), ctx, Map.of(), List.of(bridge))
                .chunks()
                .getFirst();
        var batch = PreparedBatch.prepare(
                UUID.randomUUID(),
                ModelRoute.STANDARD,
                List.of(planned),
                false,
                "llm-causal-batch@test",
                "test-estimator",
                1000,
                1000);
        var inputGroup = batch.input().groups().getFirst();
        var inputPair = inputGroup.pairs().getFirst();
        var intermediateRef = inputPair.mechanismCandidates().getFirst().intermediateEventRef();
        var evidence = evidenceRef(batch, intermediateRef);
        var output = output(List.of(new AnalysisBatchOutput.OutputGroup(
                inputGroup.ref(),
                List.of(pair(batch, inputGroup, inputPair, evidence)),
                List.of(),
                List.of(),
                List.of(),
                List.of())));

        var validation = new BatchResultValidator(settings)
                .validate(batch, output)
                .groups()
                .get(planned.chunk().key());

        assertThat(validation.invalid()).isEmpty();
        assertThat(validation.valid()).hasSize(1);
    }

    private PreparedBatch batch() {
        var ctx = new HashMap<>(contexts(id(1), id(11), id(12)));
        ctx.putAll(contexts(id(2), id(11), id(12)));
        var t1 = plan(settings, group(id(1), 1, id(11), id(12)), READY, ctx);
        var t2 = plan(settings, group(id(2), 1, id(11), id(12)), READY.plusSeconds(1), ctx);
        return PreparedBatch.prepare(
                UUID.randomUUID(),
                ModelRoute.STANDARD,
                List.of(t2, t1),
                false,
                "llm-causal-batch@test",
                "test-estimator",
                1000,
                1000);
    }

    private static String evidenceRef(PreparedBatch batch, String eventRef) {
        return batch.input().evidence().stream()
                .filter(item -> item.eventRef().equals(eventRef))
                .findFirst()
                .orElseThrow()
                .ref();
    }

    private static AnalysisBatchOutput.OutputPair pair(
            PreparedBatch batch,
            AnalysisBatchInput.InputGroup group,
            AnalysisBatchInput.InputPair pair,
            String evidenceRef) {
        return new AnalysisBatchOutput.OutputPair(pair.ref(), CausalFixtures.supported(evidenceRef));
    }

    private static EvidenceLink link(String evidenceId, EvidenceLink.Position position) {
        return new EvidenceLink(
                evidenceId,
                EvidenceLink.Role.CONTEXT_ONLY,
                position,
                EvidenceLink.TargetKind.RELATION,
                EvidenceLink.RELATION_REF,
                EvidenceLink.AssertionMode.IMPLICIT,
                EvidenceLink.Strength.WEAK,
                "r");
    }

    private static AnalysisBatchOutput output(List<AnalysisBatchOutput.OutputGroup> groups) {
        return new AnalysisBatchOutput(
                new ArrayList<>(groups),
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
    }
}
