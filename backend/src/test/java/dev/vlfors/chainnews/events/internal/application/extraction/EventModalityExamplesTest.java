package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class EventModalityExamplesTest {

    private static final String FIXTURE_ROOT = "fixtures/event-extraction/modalities/";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final EventMentionValidator validator = new EventMentionValidator();

    @ParameterizedTest
    @MethodSource("modalityCases")
    void deserializesAndValidatesTheExample(ModalityCase example) throws IOException {
        var response = readFixture(example.resource());

        assertThat(response.eventMentions()).singleElement().satisfies(draft -> {
            assertThat(draft.modality()).isEqualTo(example.expectedModality());
            assertThat(draft.statement()).isEqualTo(example.expectedStatement());
            assertThat(validator.validate(draft)).isSameAs(draft);
        });
    }

    @Test
    void examplesCoverEverySupportedModality() {
        var coveredModalities =
                modalityCases().map(ModalityCase::expectedModality).toList();

        assertThat(coveredModalities).containsExactlyInAnyOrder(EventModality.values());
    }

    private ModalityFixtureResponse readFixture(String resource) throws IOException {
        var classLoader = EventModalityExamplesTest.class.getClassLoader();
        try (var input = Objects.requireNonNull(
                classLoader.getResourceAsStream(FIXTURE_ROOT + resource), "Missing modality fixture: " + resource)) {
            return objectMapper.readValue(input, ModalityFixtureResponse.class);
        }
    }

    private static Stream<ModalityCase> modalityCases() {
        return Stream.of(
                new ModalityCase("occurred.json", EventModality.OCCURRED, "Acme acquired Beta"),
                new ModalityCase("ongoing.json", EventModality.ONGOING, "The regulator is investigating Acme"),
                new ModalityCase("planned.json", EventModality.PLANNED, "Acme plans to close its factory next year"),
                new ModalityCase("possible.json", EventModality.POSSIBLE, "Acme may acquire Beta"),
                new ModalityCase("denied.json", EventModality.DENIED, "Acme denied acquiring Beta"));
    }

    private record ModalityCase(String resource, EventModality expectedModality, String expectedStatement) {}

    private record ModalityFixtureResponse(List<EventMentionDraft> eventMentions) {}
}
