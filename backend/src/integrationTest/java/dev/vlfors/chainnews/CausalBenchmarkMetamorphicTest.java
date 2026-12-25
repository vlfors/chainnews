package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkMetamorphicTest {
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void surfaceChangesPreserveGoldSemanticsAndCorpusValidity() {
        var original = ScriptedBenchmarkChat.readSet();
        var transformed = CausalBenchmarkMetamorphic.transform(original, 101L, json);

        assertThat(CausalBenchmarkSetValidator.validate(transformed)).isEmpty();
        assertThat(CausalBenchmarkMetamorphic.goldSemantics(transformed))
                .isEqualTo(CausalBenchmarkMetamorphic.goldSemantics(original));
        assertThat(ids(transformed.path("articles"))).isNotEqualTo(ids(original.path("articles")));
        assertThat(ids(transformed.path("pairs"))).isNotEqualTo(ids(original.path("pairs")));
        assertThat(transformed.path("articles").toString())
                .contains("construction steel and cement advanced 14% in Tokyo")
                .doesNotContain("construction steel and cement rose 14% in Tokyo");
        for (var article : transformed.path("articles")) {
            for (var mention : article.path("expectedMentions")) {
                assertThat(article.path("content").asString())
                        .as(article.path("id").asString() + ":"
                                + mention.path("statement").asString())
                        .contains(mention.path("statement").asString());
            }
        }
    }

    @Test
    void strictScorerIsInvariantToMetamorphicOrderAndSurfaceForm() {
        var original = ScriptedBenchmarkChat.readSet();
        var transformed = CausalBenchmarkMetamorphic.transform(original, 116L, json);
        var originalObservations = goldObservations(original);
        var transformedObservations = goldObservations(transformed);

        var originalScore = CausalBenchmarkV2Score.score(original, originalObservations);
        var transformedScore = CausalBenchmarkV2Score.score(transformed, transformedObservations);
        CausalBenchmarkV2Score.applyStrictQualityGate(originalScore);
        CausalBenchmarkV2Score.applyStrictQualityGate(transformedScore);

        assertThat(transformedScore.get("stageMetrics")).isEqualTo(originalScore.get("stageMetrics"));
        assertThat(transformedScore.get("confusion")).isEqualTo(originalScore.get("confusion"));
        assertThat(transformedScore).containsEntry("gatePass", true);
        assertThat(CausalBenchmarkV2Score.stability(originalObservations, transformedObservations))
                .containsEntry("stable", true);
    }

    private static List<CausalBenchmarkV2Score.Observation> goldObservations(JsonNode dataset) {
        var result = new ArrayList<CausalBenchmarkV2Score.Observation>();
        for (var pair : dataset.path("pairs")) {
            var decision = switch (pair.path("expectedDecision").asString()) {
                case "ACCEPT" -> "ACCEPT";
                case "NOT_ACCEPT" -> "REJECT";
                default -> "DEFER";
            };
            var explicit = pair.path("explicitEndToEndClaim").asBoolean(false);
            var implicit = "IMPLICIT_MECHANISM".equals(pair.path("inferenceMode").asString());
            result.add(new CausalBenchmarkV2Score.Observation(
                    pair.path("id").asString(),
                    "METAMORPHIC",
                    1,
                    false,
                    decision,
                    pair.path("label").asString(),
                    false,
                    "REVIEWED",
                    "NONE",
                    "SCRIPTED",
                    0.0,
                    true,
                    explicit,
                    "event:" + pair.path("cause").asString(),
                    "event:" + pair.path("effect").asString(),
                    explicit,
                    true,
                    false,
                    0,
                    implicit));
        }
        return List.copyOf(result);
    }

    private static List<String> ids(JsonNode values) {
        var ids = new ArrayList<String>();
        values.forEach(value -> ids.add(value.path("id").asString()));
        return ids;
    }
}
