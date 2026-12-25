package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.application.port.EventExtractionResponseException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class EventExtractionJsonSchemaValidatorTest {

    private final EventExtractionJsonSchemaValidator validator =
            new EventExtractionJsonSchemaValidator(new ObjectMapper());
    private final EventExtractionJsonSchemaValidator propositionValidator =
            new EventExtractionJsonSchemaValidator(new ObjectMapper(), true);

    @Test
    void acceptsAnEmptyEventMentionEnvelope() {
        validator.validate("{\"eventMentions\":[]}");
    }

    @Test
    void requiresOnlyTheEventMentionEnvelope() {
        assertThat(invalidResponse("{}").violations())
                .anySatisfy(violation -> assertThat(violation).contains("eventMentions"));
        validator.validate(validMention().replace("\"key\":\"E1\",", ""));
    }

    @Test
    void legacyCombinedEnvelopeRemainsReadableForReplay() {
        propositionValidator.validate(validMention());
    }

    @Test
    void acceptsOntologyV3TypesAndLeavesClaimFieldsToTheApplication() {
        validator.validate(validMention()
                .replace("\"type\":\"ACQUISITION\"", "\"type\":\"FUND_FLOW\"")
                .replace("\"relationClaims\":[]", "\"relationClaims\":[{\"anything\":true}]"));
    }

    @Test
    void acceptsACompleteEventMention() throws IOException {
        validator.validate(readFixture("fixtures/event-extraction/event-types/finance.json"));
    }

    @Test
    void acceptsAV2EventTypeAndArgumentRole() {
        validator.validate(validMention()
                .replace("\"type\":\"ACQUISITION\"", "\"type\":\"TECHNOLOGY_ADOPTION\"")
                .replace(
                        "\"arguments\":[]",
                        "\"arguments\":[{"
                                + "\"role\":\"ADOPTER\","
                                + "\"value\":\"Acme\","
                                + "\"segmentId\":\"P001\"}]"));
    }

    @Test
    void rejectsMalformedJsonWithoutIncludingRawResponseInTheExceptionMessage() {
        var rawResponse = "{\"eventMentions\":[secret";

        var exception = invalidResponse(rawResponse);

        assertThat(exception.getMessage())
                .isEqualTo("LLM response violates event extraction response "
                        + "schema (1 violation(s)): $ [syntax]: malformed JSON")
                .doesNotContain(rawResponse);
        assertThat(exception.violations()).containsExactly("$ [syntax]: malformed JSON");
        assertThat(exception).isInstanceOf(EventExtractionResponseException.class);
    }

    @Test
    void rejectsMarkdownCodeFencesAroundOtherwiseValidJson() {
        var rawResponse = """
                ```json
                {"eventMentions":[]}
                ```
                """;

        var exception = invalidResponse(rawResponse);

        assertThat(exception.violations()).containsExactly("$ [syntax]: malformed JSON");
    }

    @Test
    void rejectsEmptyAndBlankResponses() {
        var emptyException = invalidResponse("");
        var blankException = invalidResponse(" \n\t");

        assertThat(emptyException.violations()).containsExactly("$ [syntax]: malformed JSON");
        assertThat(blankException.violations()).containsExactly("$ [syntax]: malformed JSON");
    }

    @Test
    void rejectsTextAfterTheJsonDocument() {
        var exception = invalidResponse("{\"eventMentions\":[]} Here is the requested result.");

        assertThat(exception.violations()).containsExactly("$ [syntax]: malformed JSON");
    }

    @Test
    void rejectsTheOldEventsEnvelope() {
        var exception = invalidResponse("{\"events\":[]}");

        assertThat(exception.violations())
                .anyMatch(violation -> violation.contains("[required]"))
                .anyMatch(violation -> violation.contains("[additionalProperties]"));
    }

    @Test
    void rejectsNullInsteadOfTheEventMentionArray() {
        var exception = invalidResponse("{\"eventMentions\":null}");

        assertThat(exception.violations()).anyMatch(violation -> violation.contains("[type]"));
    }

    @Test
    void leavesMentionFieldValidationToThePerElementBoundary() {
        var response = validMention().replace("\"modality\":\"OCCURRED\"", "\"modality\":\"RUMORED\"");
        validator.validate(response);
    }

    @Test
    void rejectsExtraRootFieldsButAllowsElementLevelAuditFields() {
        var rootException = invalidResponse("{\"eventMentions\":[],\"provider\":\"ollama\"}");
        var nested = validMention()
                .replace(
                        "\"statement\":\"Acme acquired Beta\"",
                        "\"statement\":\"Acme acquired Beta\",\"confidence\":0.9");

        assertThat(rootException.violations()).anyMatch(violation -> violation.contains("[additionalProperties]"));
        validator.validate(nested);
    }

    @Test
    void permitsAMalformedElementSoValidNeighboursCanSurviveDecoding() {
        var response = validMention().replace(",\"evidence\":[{\"segmentId\":\"P001\"}]", "");

        validator.validate(response);
    }

    @Test
    void defersInvalidSegmentIdsToApplicationGrounding() {
        var response = validMention().replace("P001", "paragraph-1");

        validator.validate(response);
    }

    private InvalidEventExtractionResponseException invalidResponse(String response) {
        return catchThrowableOfType(InvalidEventExtractionResponseException.class, () -> validator.validate(response));
    }

    private static String validMention() {
        return "{\"relationClaims\":[],\"eventMentions\":[{"
                + "\"key\":\"E1\","
                + "\"type\":\"ACQUISITION\","
                + "\"statement\":\"Acme acquired Beta\","
                + "\"modality\":\"OCCURRED\","
                + "\"trigger\":{\"text\":\"acquired\","
                + "\"segmentId\":\"P001\"},"
                + "\"arguments\":[],"
                + "\"time\":{\"expression\":null,\"start\":null,"
                + "\"end\":null,\"kind\":\"UNKNOWN\","
                + "\"granularity\":\"UNKNOWN\",\"segmentId\":null},"
                + "\"evidence\":[{\"segmentId\":\"P001\"}]"
                + "}]}";
    }

    private static String readFixture(String resource) throws IOException {
        var classLoader = EventExtractionJsonSchemaValidatorTest.class.getClassLoader();
        try (var input =
                Objects.requireNonNull(classLoader.getResourceAsStream(resource), "Missing fixture: " + resource)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
