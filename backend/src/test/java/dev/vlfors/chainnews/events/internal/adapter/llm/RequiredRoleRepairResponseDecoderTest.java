package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleArgumentDraft;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.Arrays;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class RequiredRoleRepairResponseDecoderTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RequiredRoleRepairResponseDecoder decoder = new RequiredRoleRepairResponseDecoder(objectMapper);

    @Test
    void decodesPatchesWithExactEvidence() {
        var patches = decoder.decode("""
                {"patches":[{"mentionIndex":2,"arguments":[{"role":"ASSET",
                "value":"Bitcoin","evidence":{"segmentId":"P001",
                "quote":"Bitcoin rose"}}]}]}
                """);

        assertThat(patches).singleElement().satisfies(patch -> {
            assertThat(patch.mentionIndex()).isEqualTo(2);
            assertThat(patch.arguments())
                    .containsExactly(
                            new RequiredRoleArgumentDraft(EventArgumentRole.ASSET, "Bitcoin", "P001", "Bitcoin rose"));
        });
    }

    @Test
    void acceptsAnEmptyPatchList() {
        assertThat(decoder.decode("{\"patches\":[]}")).isEmpty();
    }

    @Test
    void rejectsArgumentWithoutQuote() {
        assertThatExceptionOfType(InvalidEventExtractionResponseException.class).isThrownBy(() -> decoder.decode("""
                        {"patches":[{"mentionIndex":0,"arguments":[{"role":"ASSET",
                        "value":"Bitcoin","evidence":{"segmentId":"P001"}}]}]}
                        """));
    }

    @Test
    void rejectsAttemptToRewriteMentionFields() {
        assertThatExceptionOfType(InvalidEventExtractionResponseException.class).isThrownBy(() -> decoder.decode("""
                        {"patches":[{"mentionIndex":0,"type":"FUNDING",
                        "arguments":[{"role":"ASSET","value":"Bitcoin",
                        "evidence":{"segmentId":"P001","quote":"Bitcoin"}}]}]}
                        """));
    }

    @Test
    void rejectsPatchWithoutArguments() {
        assertThatExceptionOfType(InvalidEventExtractionResponseException.class)
                .isThrownBy(() -> decoder.decode("{\"patches\":[{\"mentionIndex\":0,\"arguments\":[]}]}"));
    }

    @Test
    void rejectsAFullExtractionResponse() {
        assertThatExceptionOfType(InvalidEventExtractionResponseException.class)
                .isThrownBy(() -> decoder.decode("{\"eventMentions\":[]}"));
    }

    @Test
    void schemaRolesMatchTheApplicationRoles() throws IOException {
        try (var input = getClass()
                .getClassLoader()
                .getResourceAsStream("schemas/event-extraction/required-role-repair/v1/response.schema.json")) {
            var schema = objectMapper.readTree(input);
            var roles = StreamSupport.stream(
                            schema.path("$defs")
                                    .path("argument")
                                    .path("properties")
                                    .path("role")
                                    .path("enum")
                                    .spliterator(),
                            false)
                    .map(node -> node.asString())
                    .toList();

            assertThat(roles)
                    .containsExactlyInAnyOrderElementsOf(Arrays.stream(EventArgumentRole.values())
                            .map(Enum::name)
                            .toList());
        }
    }
}
