package dev.vlfors.chainnews.causality.internal.domain;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class CausalAssessmentTest {
    private static final CausalAssessment.Limits LIMITS = new CausalAssessment.Limits(6, 3, 400);

    @Test
    void connectedChainWithKnownEvidenceIsValid() {
        assertThat(supported(List.of(step(1, "SOURCE", "m1", "e1"), step(2, "m1", "TARGET", "e2")))
                        .violations(Set.of("e1", "e2"), LIMITS))
                .isEmpty();
    }

    @Test
    void brokenCyclicOrMisanchoredChainsAreRejected() {
        assertThat(supported(List.of(step(1, "SOURCE", "m1", "e1"), step(2, "m2", "TARGET", "e1")))
                        .violations(Set.of("e1"), LIMITS))
                .contains("MECHANISM_BROKEN");
        assertThat(supported(List.of(
                                step(1, "SOURCE", "m1", "e1"),
                                step(2, "m1", "m1", "e1"),
                                step(3, "m1", "TARGET", "e1")))
                        .violations(Set.of("e1"), LIMITS))
                .contains("MECHANISM_CYCLE");
        assertThat(supported(List.of(step(1, "m1", "TARGET", "e1"))).violations(Set.of("e1"), LIMITS))
                .contains("MECHANISM_START");
        assertThat(supported(List.of(step(2, "SOURCE", "TARGET", "e1"))).violations(Set.of("e1"), LIMITS))
                .contains("MECHANISM_SEQUENCE");
    }

    @Test
    void inventedEvidenceAndSupportedWithoutMechanismOrTypeAreRejected() {
        assertThat(supported(List.of(step(1, "SOURCE", "TARGET", "e9"))).violations(Set.of("e1"), LIMITS))
                .contains("UNKNOWN_EVIDENCE");
        assertThat(supported(List.of()).violations(Set.of("e1"), LIMITS)).contains("SUPPORTED_WITHOUT_MECHANISM");
        var untyped = new CausalAssessment(
                null,
                CausalAssessment.Conclusion.SUPPORTED,
                List.of(),
                0.5,
                List.of(step(1, "SOURCE", "TARGET", "e1")),
                stepLinks(List.of(step(1, "SOURCE", "TARGET", "e1"))),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                "r");
        assertThat(untyped.violations(Set.of("e1"), LIMITS)).containsExactly("SUPPORTED_WITHOUT_TYPE");
        assertThat(CausalAssessment.missingGroundedContext().violations(Set.of(), LIMITS))
                .isEmpty();
        assertThat(CausalAssessment.temporalIncompatible().violations(Set.of(), LIMITS))
                .isEmpty();
    }

    @Test
    void stepEvidenceMustEqualTheTypedLinksOfThatStep() {
        var chain = List.of(step(1, "SOURCE", "TARGET", "e1"));
        var withoutLink = new CausalAssessment(
                CausalAssessment.RelationType.CONTRIBUTES_TO,
                CausalAssessment.Conclusion.SUPPORTED,
                List.of(),
                0.5,
                chain,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                "r");
        assertThat(withoutLink.violations(Set.of("e1"), LIMITS)).containsExactly("MECHANISM_EVIDENCE_MISMATCH");
    }

    @Test
    void linkTargetsAndClosedCodeVocabulariesAreChecked() {
        var chain = List.of(step(1, "SOURCE", "TARGET", "e1"));
        var links = new ArrayList<>(stepLinks(chain));
        links.add(new EvidenceLink(
                "e1",
                EvidenceLink.Role.CONTEXT_ONLY,
                EvidenceLink.Position.CONTEXT_ONLY,
                EvidenceLink.TargetKind.MECHANISM_STEP,
                "s7",
                EvidenceLink.AssertionMode.IMPLICIT,
                EvidenceLink.Strength.WEAK,
                "r"));
        var invalid = new CausalAssessment(
                CausalAssessment.RelationType.CONTRIBUTES_TO,
                CausalAssessment.Conclusion.SUPPORTED,
                List.of("SOMETHING_NEW"),
                0.5,
                chain,
                links,
                List.of(),
                List.of(),
                List.of("FEELS_UNCERTAIN"),
                List.of(),
                "r");
        assertThat(invalid.violations(Set.of("e1"), LIMITS))
                .contains("LINK_TARGET_INVALID", "UNKNOWN_REASON_CODE", "UNKNOWN_UNCERTAINTY_CODE");
        var rejectedWithType = new CausalAssessment(
                CausalAssessment.RelationType.CAUSES,
                CausalAssessment.Conclusion.NOT_SUPPORTED,
                List.of(),
                0.1,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                "r");
        assertThat(rejectedWithType.violations(Set.of(), LIMITS))
                .containsExactly("NOT_SUPPORTED_WITHOUT_REASON", "TYPE_WITHOUT_SUPPORT");
    }

    @Test
    void duplicateDirectedLinksAreRejectedButOneEvidenceMayTargetSeveralSteps() {
        var chain = List.of(step(1, "SOURCE", "m1", "e1"), step(2, "m1", "TARGET", "e1"));
        assertThat(supported(chain).violations(Set.of("e1"), LIMITS)).isEmpty();
        var links = new ArrayList<>(stepLinks(chain));
        links.add(links.getFirst());
        var duplicated = new CausalAssessment(
                CausalAssessment.RelationType.CONTRIBUTES_TO,
                CausalAssessment.Conclusion.SUPPORTED,
                List.of(),
                0.5,
                chain,
                links,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                "r");
        assertThat(duplicated.violations(Set.of("e1"), LIMITS)).containsExactly("DUPLICATE_EVIDENCE");
    }

    @Test
    void evidenceMappingTranslatesEveryReference() {
        var mapped = supported(List.of(step(1, "SOURCE", "TARGET", "e1"))).mapEvidence(ref -> "id-" + ref);
        assertThat(mapped.mechanismChain().getFirst().evidenceIds()).containsExactly("id-e1");
        assertThat(mapped.evidenceLinks())
                .allSatisfy(link -> assertThat(link.evidenceId()).isEqualTo("id-e1"));
        assertThat(mapped.evidenceLinks().getFirst().targetRef()).isEqualTo("s1");
    }

    private static CausalAssessment supported(List<MechanismStep> chain) {
        return new CausalAssessment(
                CausalAssessment.RelationType.CONTRIBUTES_TO,
                CausalAssessment.Conclusion.SUPPORTED,
                List.of("MECHANISM_GROUNDED"),
                0.6,
                chain,
                stepLinks(chain),
                List.of(),
                List.of(),
                List.of("NO_COUNTER_EVIDENCE_PROVIDED"),
                List.of(),
                "short rationale");
    }

    private static List<EvidenceLink> stepLinks(List<MechanismStep> chain) {
        return chain.stream()
                .flatMap(step -> step.evidenceIds().stream()
                        .map(id -> new EvidenceLink(
                                id,
                                EvidenceLink.Role.MECHANISM_STATEMENT,
                                EvidenceLink.Position.SUPPORTS,
                                EvidenceLink.TargetKind.MECHANISM_STEP,
                                step.stepRef(),
                                EvidenceLink.AssertionMode.EXPLICIT,
                                EvidenceLink.Strength.MODERATE,
                                "supports the step")))
                .toList();
    }

    private static MechanismStep step(int sequence, String cause, String effect, String evidence) {
        return new MechanismStep(
                sequence, cause, effect, "change", List.of(evidence), MechanismStep.Support.SUPPORTED, List.of());
    }
}
