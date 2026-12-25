package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkRel143TopicReportTest {

    @Test
    void reportsEveryFrozenTopicWithAFullLossFunnelCostAndTime() {
        var dataset = CausalBenchmarkFixtures.read("benchmark-set-rel143-v1.json");
        var pairRows = new ArrayList<Map<String, Object>>();
        var strict = new ArrayList<Map<String, Object>>();
        for (var pair : dataset.path("pairs")) {
            var id = pair.path("id").asString();
            var implicit =
                    "IMPLICIT_MECHANISM".equals(pair.path("inferenceMode").asString());
            var explicit = pair.path("explicitEndToEndClaim").asBoolean();
            var row = new LinkedHashMap<String, Object>();
            row.put("id", id);
            row.put("endpointsPresent", true);
            row.put("proposition", explicit);
            row.put("candidateBinding", explicit);
            row.put("groundedMechanism", implicit);
            row.put("finalPathAuditAccepted", implicit);
            row.put("costUsd", 0.0);
            row.put("best", Map.of("analysis", "complete", "reviewDetails", List.of(Map.of("tier", "TERRA"))));
            pairRows.add(Map.copyOf(row));
            var expected = pair.path("expectedDecision").asString();
            strict.add(Map.of(
                    "id",
                    id,
                    "expectedDecision",
                    expected,
                    "observedDecision",
                    "N01".equals(id)
                            ? "ABSENT"
                            : implicit ? "PATH_CONFIRMED" : "NOT_ACCEPT".equals(expected) ? "REJECT" : expected,
                    "observedStage",
                    "REVIEWED",
                    "correct",
                    true,
                    "firstLoss",
                    "REVIEW:COMPLETE"));
        }
        var score = new LinkedHashMap<String, Object>();
        score.put("stageMetrics", Map.of("strictPairResults", strict));
        score.put("unexpectedAccepted", List.of());
        var cost = Map.<String, Object>of("costStatus", "VERIFIED_ZERO_EXTERNAL_CALLS", "estimatedUsd", 0.0);

        var report = CausalBenchmarkRel143TopicReport.create(
                dataset,
                pairRows,
                score,
                cost,
                "IDLE",
                Duration.ofSeconds(42),
                CausalBenchmarkRel143TopicReport.Mode.SCRIPTED);

        assertThat(report).containsEntry("gatePass", true).containsEntry("sharedRunElapsedMillis", 42_000L);
        assertThat((List<?>) report.get("topics")).hasSize(3).allSatisfy(topic -> {
            @SuppressWarnings("unchecked")
            var topicReport = (Map<String, Object>) topic;
            assertThat(topicReport)
                    .containsEntry("gatePass", true)
                    .containsKey("lossFunnel")
                    .containsKey("pairDecisionEstimatedUsd")
                    .containsEntry("sharedRunElapsedMillis", 42_000L);
            if ("URBAN_ENVIRONMENT".equals(topicReport.get("id"))) {
                @SuppressWarnings("unchecked")
                var lossFunnel = (Map<String, Object>) topicReport.get("lossFunnel");
                @SuppressWarnings("unchecked")
                var finalDecision = (Map<String, Object>) lossFunnel.get("finalDecision");
                assertThat(finalDecision).containsEntry("fraction", "5/5");
            }
        });
    }
}
