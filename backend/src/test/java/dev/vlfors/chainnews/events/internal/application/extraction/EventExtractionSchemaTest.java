package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

/** Replay coverage for deprecated schemas. The production validator uses v8. */
class EventExtractionSchemaTest {

    private static final String SCHEMA_RESOURCE = "schemas/event-extraction/v4/response.schema.json";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void retainsDeprecatedSchemasForHistoricalReplay() {
        for (int version = 1; version <= 7; version++) {
            var path = "schemas/event-extraction/v" + version + "/response.schema.json";
            assertThat(getClass().getClassLoader().getResource(path)).as(path).isNotNull();
        }
    }

    @Test
    void usesEventMentionsAndRelationClaimsAsTheResponseEnvelope() throws IOException {
        var schema = readSchema();

        assertThat(schema.path("additionalProperties").asBoolean()).isFalse();
        assertThat(schema.path("properties").size()).isEqualTo(2);
        assertThat(schema.path("properties").has("events")).isFalse();
        assertThat(textValues(schema.path("required"))).containsExactlyInAnyOrder("eventMentions", "relationClaims");
        assertThat(schema.path("properties").path("eventMentions").path("type").asString())
                .isEqualTo("array");
        assertThat(schema.path("properties")
                        .path("relationClaims")
                        .path("items")
                        .path("type")
                        .asString())
                .isEqualTo("object");
    }

    @Test
    void requiresTheV4EventMentionDraftFields() throws IOException {
        var schema = readSchema();
        var requiredFields =
                schema.path("properties").path("eventMentions").path("items").path("required");

        assertThat(textValues(requiredFields))
                .containsExactlyInAnyOrder("key", "type", "statement", "modality", "arguments", "time", "evidence");
        assertThat(textValues(requiredFields)).doesNotContain("trigger");
    }

    @Test
    void keepsSchemaModalitiesAlignedWithTheJavaContract() throws IOException {
        var schema = readSchema();
        var schemaModalities = schema.path("properties")
                .path("eventMentions")
                .path("items")
                .path("properties")
                .path("modality")
                .path("enum");
        var contractModalities =
                Arrays.stream(EventModality.values()).map(Enum::name).toList();

        assertThat(textValues(schemaModalities)).containsExactlyInAnyOrderElementsOf(contractModalities);
    }

    @Test
    void keepsSchemaEventTypesAlignedWithTheJavaContract() throws IOException {
        var schemaTypes = readSchema()
                .path("properties")
                .path("eventMentions")
                .path("items")
                .path("properties")
                .path("type")
                .path("enum");
        var contractTypes = Arrays.stream(EventType.values()).map(Enum::name).toList();

        assertThat(textValues(schemaTypes)).containsExactlyInAnyOrderElementsOf(contractTypes);
    }

    @Test
    void keepsSchemaArgumentRolesAlignedWithTheJavaContract() throws IOException {
        var schemaRoles = readSchema()
                .path("$defs")
                .path("argument")
                .path("properties")
                .path("role")
                .path("enum");
        var contractRoles =
                Arrays.stream(EventArgumentRole.values()).map(Enum::name).toList();

        assertThat(textValues(schemaRoles)).containsExactlyInAnyOrderElementsOf(contractRoles);
    }

    @Test
    void keepsSchemaTimeKindsAlignedWithTheJavaContract() throws IOException {
        var schema = readSchema();
        var schemaKinds = schema.path("$defs")
                .path("time")
                .path("properties")
                .path("kind")
                .path("enum");
        var contractKinds =
                Arrays.stream(EventTimeKind.values()).map(Enum::name).toList();

        assertThat(textValues(schemaKinds)).containsExactlyInAnyOrderElementsOf(contractKinds);
    }

    @Test
    void keepsSchemaTimeGranularitiesAlignedWithTheJavaContract() throws IOException {
        var schema = readSchema();
        var schemaGranularities = schema.path("$defs")
                .path("time")
                .path("properties")
                .path("granularity")
                .path("enum");
        var contractGranularities =
                Arrays.stream(TimeGranularity.values()).map(Enum::name).toList();

        assertThat(textValues(schemaGranularities)).containsExactlyInAnyOrderElementsOf(contractGranularities);
    }

    @Test
    void requiresAllTimeFieldsAndDoesNotExposeTheReplacedPrecisionField() throws IOException {
        var time = readSchema().path("$defs").path("time");

        assertThat(textValues(time.path("required")))
                .containsExactlyInAnyOrder("expression", "kind", "granularity", "start", "end", "segmentId");
        assertThat(time.path("properties").has("precision")).isFalse();
    }

    @Test
    void requiresAtLeastOneEvidenceReference() throws IOException {
        var schema = readSchema();
        var evidence = schema.path("properties")
                .path("eventMentions")
                .path("items")
                .path("properties")
                .path("evidence");

        assertThat(evidence.path("minItems").asInt()).isEqualTo(1);
        assertThat(evidence.path("items").path("$ref").asString()).isEqualTo("#/$defs/evidenceReference");
    }

    private JsonNode readSchema() throws IOException {
        var classLoader = EventExtractionSchemaTest.class.getClassLoader();
        try (var input = Objects.requireNonNull(
                classLoader.getResourceAsStream(SCHEMA_RESOURCE), "Missing schema resource: " + SCHEMA_RESOURCE)) {
            return objectMapper.readTree(input);
        }
    }

    private static Iterable<String> textValues(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false)
                .map(JsonNode::asString)
                .toList();
    }
}
