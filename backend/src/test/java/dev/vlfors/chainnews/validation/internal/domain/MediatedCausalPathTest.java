package dev.vlfors.chainnews.validation.internal.domain;

import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MediatedCausalPathTest {
    private static final UUID SOURCE = new UUID(0, 1);
    private static final UUID TARGET = new UUID(0, 2);

    @Test
    void retainsGroundedAndHypothesizedStepsWithoutInventingAnIntermediateEvent() {
        var path = MediatedCausalPath.capture(
                UUID.randomUUID(),
                1,
                SOURCE,
                TARGET,
                MediatedCausalPath.Mediation.MEDIATED,
                MediatedCausalPath.Status.ACTIVE,
                List.of(
                        step(
                                1,
                                "SOURCE",
                                "MARKET_LIQUIDITY",
                                MediatedCausalPath.Basis.CASE_EVIDENCE,
                                List.of("case-evidence-1")),
                        step(2, "MARKET_LIQUIDITY", "TARGET", MediatedCausalPath.Basis.HYPOTHESIZED, List.of())),
                Instant.parse("2026-11-17T00:00:00Z"));

        assertThat(path.steps())
                .extracting(MediatedCausalPath.Step::basis)
                .containsExactly(MediatedCausalPath.Basis.CASE_EVIDENCE, MediatedCausalPath.Basis.HYPOTHESIZED);
        assertThat(path.endToEndRelationId()).isNull();
        assertThat(path.materialFingerprint()).hasSize(64);
    }

    @Test
    void rejectsReversedBrokenAndCommonCauseShapesAsDirectedPaths() {
        assertThatThrownBy(() -> MediatedCausalPath.capture(
                        UUID.randomUUID(),
                        1,
                        SOURCE,
                        TARGET,
                        MediatedCausalPath.Mediation.MEDIATED,
                        MediatedCausalPath.Status.ACTIVE,
                        List.of(
                                step(1, "SOURCE", "MIDDLE", MediatedCausalPath.Basis.CASE_EVIDENCE, List.of("e1")),
                                step(2, "OTHER", "TARGET", MediatedCausalPath.Basis.CASE_EVIDENCE, List.of("e2"))),
                        Instant.now()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("broken");

        assertThatThrownBy(() -> MediatedCausalPath.capture(
                        UUID.randomUUID(),
                        1,
                        SOURCE,
                        TARGET,
                        MediatedCausalPath.Mediation.MEDIATED,
                        MediatedCausalPath.Status.ACTIVE,
                        List.of(
                                step(
                                        1,
                                        "COMMON_CAUSE",
                                        "SOURCE",
                                        MediatedCausalPath.Basis.CASE_EVIDENCE,
                                        List.of("e1")),
                                step(
                                        2,
                                        "COMMON_CAUSE",
                                        "TARGET",
                                        MediatedCausalPath.Basis.CASE_EVIDENCE,
                                        List.of("e2"))),
                        Instant.now()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("endpoints must be SOURCE and TARGET");
    }

    @Test
    void neverRewritesAbsenceOfAMediatorAsDirect() {
        assertThatThrownBy(() -> MediatedCausalPath.capture(
                        UUID.randomUUID(),
                        1,
                        SOURCE,
                        TARGET,
                        MediatedCausalPath.Mediation.DIRECT,
                        MediatedCausalPath.Status.ACTIVE,
                        List.of(
                                step(1, "SOURCE", "MIDDLE", MediatedCausalPath.Basis.CASE_EVIDENCE, List.of("e1")),
                                step(2, "MIDDLE", "TARGET", MediatedCausalPath.Basis.CASE_EVIDENCE, List.of("e2"))),
                        Instant.now()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exactly one step");
    }

    private static MediatedCausalPath.Step step(
            int position, String source, String target, MediatedCausalPath.Basis basis, List<String> evidence) {
        return new MediatedCausalPath.Step(
                position,
                source,
                target,
                MediatedCausalPath.Proposition.capture(
                        "CONTRIBUTES_TO", "POSITIVE", "OCCURRED", source + " contributes to " + target),
                evidence,
                basis);
    }
}
