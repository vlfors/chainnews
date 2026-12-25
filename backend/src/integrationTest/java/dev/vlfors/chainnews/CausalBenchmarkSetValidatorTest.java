package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static dev.vlfors.chainnews.CausalBenchmarkFixtures.read;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CausalBenchmarkSetValidatorTest {

    /** Changing this hash is forbidden: create a new dataset version after explicit owner approval. */
    private static final String V6_FROZEN_SEMANTIC_SHA256 =
            "c17a5a809281413fc1b530611ddc090c77f3731215899727f830679968a2e0da";

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void usesTheBundledV6DatasetUnlessAnExternalFileIsConfigured() throws Exception {
        var bundled = CausalBenchmarkFixtures.dataset("");
        assertThat(CausalBenchmarkFixtures.validatedDataset(bundled)).isEqualTo(read("benchmark-set-v6.json"));
        var external = Path.of("external", "custom.json");
        assertThat(CausalBenchmarkFixtures.dataset(external.toString())).isEqualTo(external);
    }

    @Test
    void keepsPaidReportsOutsideBundledResources() throws Exception {
        var reports = Path.of("../reporting test/2026-11-09-causal-benchmark");
        assertThat(CausalBenchmarkFixtures.reportRoot(CausalBenchmarkFixtures.dataset(""))).isEqualTo(reports);
        var rel143 = Path.of("src/integrationTest/resources/benchmark-set-rel143-v1.json");
        assertThat(CausalBenchmarkFixtures.reportRoot(rel143)).isEqualTo(reports);
        assertThat(CausalBenchmarkFixtures.reportRoot(Path.of("external/custom.json")))
                .isEqualTo(Path.of("external").toAbsolutePath());
    }

    @Test
    void rejectsRetiredOrUnversionedDatasets() {
        var set = (ObjectNode) ScriptedBenchmarkChat.readSet();
        for (var version : List.of("", "causal-benchmark-v4", "causal-benchmark-v5")) {
            set.put("version", version);
            assertThat(CausalBenchmarkSetValidator.validate(set))
                    .extracting(CausalBenchmarkSetValidator.Problem::code)
                    .containsExactly("UNSUPPORTED_VERSION");
        }
    }

    @Test
    void v6MakesPositiveImplicitMechanismsAFirstClassGoal() throws Exception {
        var set = read("benchmark-set-v6.json");

        assertThat(set.path("version").asString()).isEqualTo("causal-benchmark-v6");
        assertThat(set.path("labelsFrozen").asBoolean()).isTrue();
        assertThat(set.path("ownerContract").path("primaryGoal").asString()).isEqualTo("IMPLICIT_CAUSAL_DISCOVERY");
        assertThat(set.path("ownerContract")
                        .path("minimumOverallStrictAccuracy")
                        .asDouble())
                .isEqualTo(0.8);
        assertThat(set.path("ownerContract")
                        .path("minimumImplicitPositiveRecall")
                        .asDouble())
                .isEqualTo(1.0);
        assertThat(set.path("ownerContract").path("v5MaySatisfyPrimaryGoal").asBoolean())
                .isFalse();
        assertThat(set.path("ownerContract")
                        .path("changeRequiresExplicitOwnerApproval")
                        .asBoolean())
                .isTrue();
        assertThat(CausalBenchmarkSetValidator.validate(set)).isEmpty();
        assertThat(set.path("articles")).hasSize(19);
        assertThat(set.path("pairs")).hasSize(10);
        assertThat(set.path("pairs"))
                .filteredOn(pair ->
                        "IMPLICIT_MECHANISM".equals(pair.path("inferenceMode").asString()))
                .hasSize(4)
                .allMatch(pair -> "ACCEPT".equals(pair.path("expectedDecision").asString())
                        && "SUPPORTED".equals(pair.path("evidenceLevel").asString())
                        && "PATH".equals(pair.path("edge").asString())
                        && !pair.path("explicitEndToEndClaim").asBoolean()
                        && pair.path("mechanismEvidence").size() >= 3);
        assertThat(set.path("pairs"))
                .filteredOn(pair ->
                        "EXPLICIT_CONTROL".equals(pair.path("inferenceMode").asString()))
                .hasSize(2)
                .allMatch(pair -> pair.path("explicitEndToEndClaim").asBoolean());
        assertThat(set.path("pairs"))
                .filteredOn(pair -> "UNCERTAIN_ALTERNATIVES"
                        .equals(pair.path("inferenceMode").asString()))
                .hasSize(2)
                .allMatch(pair -> "DEFER".equals(pair.path("expectedDecision").asString()));
        assertThat(set.path("pairs"))
                .filteredOn(pair ->
                        "HARD_NEGATIVE".equals(pair.path("inferenceMode").asString()))
                .hasSize(2)
                .allMatch(pair ->
                        "NOT_ACCEPT".equals(pair.path("expectedDecision").asString()));
    }

    @Test
    void v6SemanticContentIsFrozenAndRequiresANewVersionToChange() throws Exception {
        var canonical = json.writeValueAsBytes(read("benchmark-set-v6.json"));
        var actual =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical));

        assertThat(actual).isEqualTo(V6_FROZEN_SEMANTIC_SHA256);
    }

    @Test
    void rel143FreezesThreeTopicFamiliesWithIndependentChecksums() throws Exception {
        var datasetPath = CausalBenchmarkFixtures.path("benchmark-set-rel143-v1.json");
        var manifestPath = CausalBenchmarkRel143Freeze.defaultManifest(datasetPath);
        var set = read("benchmark-set-rel143-v1.json");

        assertThat(CausalBenchmarkSetValidator.validate(set)).isEmpty();
        var freeze = CausalBenchmarkRel143Freeze.require(datasetPath, manifestPath, set, json);

        assertThat(freeze)
                .containsEntry("pass", true)
                .containsEntry("datasetId", "rel-143-three-topic-families-v1")
                .containsEntry(
                        "canonicalDatasetSha256", "284f1879178a444605ab2c03363e6aa610514e756bf2e40db6462e58d76d28ed");
        assertThat((List<?>) freeze.get("topicFamilies")).hasSize(3);
    }

    @Test
    void rel143FreezeRejectsAnyPostFreezeDatasetChange() throws Exception {
        var datasetPath = CausalBenchmarkFixtures.path("benchmark-set-rel143-v1.json");
        var manifestPath = CausalBenchmarkRel143Freeze.defaultManifest(datasetPath);
        var changed = (ObjectNode) read("benchmark-set-rel143-v1.json").deepCopy();
        ((ObjectNode) changed.path("pairs").get(0)).put("note", "changed after freeze");

        assertThatThrownBy(() -> CausalBenchmarkRel143Freeze.require(datasetPath, manifestPath, changed, json))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("canonical dataset checksum");
    }

    @Test
    void v6OwnerContractCannotBeWeakenedInPlace() {
        var set = (ObjectNode) read("benchmark-set-v6.json").deepCopy();
        var owner = (ObjectNode) set.path("ownerContract");
        owner.put("minimumImplicitPositiveRecall", 0.75);
        owner.put("v5MaySatisfyPrimaryGoal", true);

        assertThat(CausalBenchmarkSetValidator.validate(set))
                .extracting(CausalBenchmarkSetValidator.Problem::code)
                .contains("OWNER_CONTRACT");
    }

    @Test
    void v6RejectsAnExplicitOrUngroundedImplicitPositive() {
        var set = (ObjectNode) read("benchmark-set-v6.json").deepCopy();
        for (var pair : set.path("pairs")) {
            if (!"I01".equals(pair.path("id").asString())) continue;
            ((ObjectNode) pair).put("explicitEndToEndClaim", true);
            ((ObjectNode) pair)
                    .withArray("mechanismEvidence")
                    .addObject()
                    .put("article", "UNKNOWN")
                    .put("statement", "invented mechanism");
            break;
        }
        for (var article : set.path("articles")) {
            if (!"T03".equals(article.path("id").asString())) continue;
            var object = (ObjectNode) article;
            object.put("content", object.path("content").asString() + " A tsunami struck Tokyo Bay.");
            break;
        }

        assertThat(CausalBenchmarkSetValidator.validate(set))
                .extracting(CausalBenchmarkSetValidator.Problem::code)
                .contains("IMPLICIT_POSITIVE_CONTRACT", "IMPLICIT_END_TO_END_GROUNDING", "MECHANISM_EVIDENCE");
    }

    @Test
    void diagnosticRejectsLoweredImplicitThresholds() {
        var set = CausalBenchmarkSlice.implicitDiagnostic(ScriptedBenchmarkChat.readSet());
        assertThat(CausalBenchmarkSetValidator.validate(set)).isEmpty();
        ((ObjectNode) set.path("diagnosticProfile")).put("minimumImplicitPositiveRecall", 0.5);
        assertThat(CausalBenchmarkSetValidator.validate(set))
                .extracting(CausalBenchmarkSetValidator.Problem::code)
                .contains("DIAGNOSTIC_PROFILE");
    }

    @Test
    void rejectsUnsupportedTypesAndUngroundedStatements() {
        var set = ScriptedBenchmarkChat.readSet();
        ((ObjectNode) set.path("pairs").get(0)).remove("causeEquivalentStatements");
        ((ObjectNode) set.path("articles").get(0).path("expectedMentions").get(0))
                .put("type", "UNSUPPORTED_EVENT");
        var incidental = (ArrayNode) set.path("incidentalRelations");
        incidental.addObject().put("id", "missing").put("article", "UNKNOWN");
        incidental.addObject().put("id", "ungrounded").put("article", "T01").put("reason", "");

        assertThat(CausalBenchmarkSetValidator.validate(set))
                .extracting(CausalBenchmarkSetValidator.Problem::code)
                .contains("ENDPOINT_EQUIVALENCE", "UNSUPPORTED_TYPE", "UNKNOWN_ARTICLE", "INCIDENTAL_RELATION");
    }

    @Test
    void detectsIncorrectWeekdaysAndRelativeDates() {
        var set = ScriptedBenchmarkChat.readSet();
        ((ObjectNode) set.path("articles").get(0))
                .put("content", "On Tuesday, October 5, 2026, an event occurred.");
        ((ObjectNode) set.path("articles").get(2))
                .put("content", "On Wednesday, October 7, 2026, a day earlier was cited.");

        assertThat(CausalBenchmarkSetValidator.validate(set))
                .extracting(CausalBenchmarkSetValidator.Problem::code)
                .contains("WEEKDAY_MISMATCH", "RELATIVE_DATE_MISMATCH");
    }

    @Test
    void reportsBrokenReferencesDuplicatesAndOrder() {
        var set = ScriptedBenchmarkChat.readSet();
        var articles = (ArrayNode) set.path("articles");
        var first = (ObjectNode) articles.get(0);
        first.put("content", "On Tuesday, October 6, 2099, an event occurred.");
        articles.add(first.deepCopy());
        ((ObjectNode) set.path("pairs").get(1)).put("cause", "UNKNOWN");

        assertThat(CausalBenchmarkSetValidator.validate(set))
                .extracting(CausalBenchmarkSetValidator.Problem::code)
                .contains("DUPLICATE_ID", "EVENT_AFTER_PUBLICATION", "CAUSE_AFTER_EFFECT", "UNKNOWN_ARTICLE");
    }
}
