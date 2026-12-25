package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CausalHttpAttemptFormulaTest {
    @Test
    void scriptedFormulaCountsBaseRepairTerraAndSolExactly() {
        var result = CausalHttpAttemptFormula.calculate(new CausalHttpAttemptFormula.Components(4, 1, 3, 2), 1, 1, 1);

        assertThat(result).containsEntry("httpAttemptBound", 10L).containsEntry("exact", true);
    }

    @Test
    void failoverMakesTheSameCompositionAnExplicitBound() {
        var result = CausalHttpAttemptFormula.calculate(new CausalHttpAttemptFormula.Components(4, 1, 3, 2), 1, 3, 1);

        assertThat(result).containsEntry("httpAttemptBound", 16L).containsEntry("exact", false);
    }
}
