package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkUnexpectedAcceptedClassifierTest {
    @Test
    void separatesPathLegsGroundedAuxiliariesUnresolvedRelationsAndFrozenViolations() {
        var audit = new CausalBenchmarkGoldEquivalence.AcceptedAudit(
                List.of(
                        relation("a", "b"),
                        relation("c", "d"),
                        relation("e", "f"),
                        Map.of("source", "g", "target", "h", "frozenExpectedDecision", "NOT_ACCEPT")),
                List.of());
        var pairRows = List.<Map<String, Object>>of(Map.of(
                "finalPathAudit",
                Map.of(
                        "legs",
                                List.of(Map.of(
                                        "causeEventId",
                                        "a",
                                        "effectEventId",
                                        "b",
                                        "evidenceStatus",
                                        "CONFIRMED_BY_FINAL_REVIEW")),
                        "alternativePaths", List.of())));

        var result = CausalBenchmarkUnexpectedAcceptedClassifier.classify(
                audit, pairRows, (source, target) -> source.equals("c") && target.equals("d"));

        assertThat(result.supportedAuxiliary())
                .extracting(row -> row.get("classification"))
                .containsExactly("CONFIRMED_INTERMEDIATE_PATH_LEG", "GROUNDED_AUXILIARY_RELATION");
        assertThat(result.unresolved())
                .singleElement()
                .satisfies(
                        row -> assertThat(row).containsEntry("classification", "UNLABELLED_RELATION_REQUIRES_REVIEW"));
        assertThat(result.falsePositives())
                .singleElement()
                .satisfies(row -> assertThat(row).containsEntry("classification", "FROZEN_EXPECTATION_VIOLATION"));
        assertThat(result.report())
                .containsEntry("outcome", "FAILED_FALSE_POSITIVES")
                .containsEntry("supportedAuxiliaryCount", 2)
                .containsEntry("unresolvedCount", 1)
                .containsEntry("falsePositiveCount", 1);
        assertThat(result.report().get("cases"))
                .asList()
                .allSatisfy(item -> assertThat(((Map<?, ?>) item).get("automaticAllowanceCreated"))
                        .isEqualTo(false));
    }

    @Test
    void keepsUnresolvedDiagnosticWhenEventTypeOrStatementIsMissing() {
        var accepted = new LinkedHashMap<String, Object>();
        accepted.put("source", "a");
        accepted.put("target", "b");
        accepted.put("sourceType", null);
        accepted.put("sourceStatement", null);

        var result = CausalBenchmarkUnexpectedAcceptedClassifier.classify(
                new CausalBenchmarkGoldEquivalence.AcceptedAudit(List.of(accepted), List.of()),
                List.of(),
                (source, target) -> false);

        assertThat(result.unresolved()).singleElement().satisfies(row -> {
            assertThat(row).containsEntry("sourceType", null).containsEntry("sourceStatement", null);
            assertThat(row).containsEntry("auditState", "UNRESOLVED");
        });
    }

    @Test
    void samePlaceAndTimeAloneDoNotAutomaticallyAllowAnExtraAcceptedRelation() {
        var accepted = new LinkedHashMap<String, Object>();
        accepted.put("source", "a");
        accepted.put("target", "b");
        accepted.put("samePlace", true);
        accepted.put("timeCompatible", true);

        var result = CausalBenchmarkUnexpectedAcceptedClassifier.classify(
                new CausalBenchmarkGoldEquivalence.AcceptedAudit(List.of(accepted), List.of()),
                List.of(),
                (source, target) -> false);

        assertThat(result.supportedAuxiliary()).isEmpty();
        assertThat(result.falsePositives()).isEmpty();
        assertThat(result.unresolved()).singleElement().satisfies(row -> {
            assertThat(row).containsEntry("classification", "UNLABELLED_RELATION_REQUIRES_REVIEW");
            assertThat(row).containsEntry("automaticAllowanceCreated", false);
        });
    }

    private static Map<String, Object> relation(String source, String target) {
        return Map.of("source", source, "target", target);
    }
}
