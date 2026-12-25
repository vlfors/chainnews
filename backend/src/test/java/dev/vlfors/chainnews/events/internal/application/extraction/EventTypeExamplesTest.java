package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class EventTypeExamplesTest {

    private static final String FIXTURE_ROOT = "fixtures/event-extraction/event-types/";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final EventMentionValidator validator = new EventMentionValidator();

    @ParameterizedTest
    @MethodSource("eventTypeExamples")
    void deserializesAndValidatesDomainExample(EventTypeExample example) throws IOException {
        var response = readFixture(example.resource());
        var segment = new ArticleSegment("P001", 0, example.segmentText().length(), example.segmentText());

        assertThat(response.eventMentions()).singleElement().satisfies(mention -> {
            assertThat(mention.type()).isEqualTo(example.expectedType());
            assertThat(validator.validate(mention, List.of(segment))).isSameAs(mention);
        });
    }

    private EventTypeExampleResponse readFixture(String resource) throws IOException {
        var classLoader = EventTypeExamplesTest.class.getClassLoader();
        try (var input = Objects.requireNonNull(
                classLoader.getResourceAsStream(FIXTURE_ROOT + resource), "Missing event type fixture: " + resource)) {
            return objectMapper.readValue(input, EventTypeExampleResponse.class);
        }
    }

    private static Stream<EventTypeExample> eventTypeExamples() {
        return Stream.of(
                new EventTypeExample("finance.json", EventType.FUNDING, "Northstar invested in Acme."),
                new EventTypeExample(
                        "technology.json", EventType.SERVICE_OUTAGE, "Acme Cloud was unavailable for two hours."),
                new EventTypeExample("regulatory.json", EventType.REGULATORY_ENFORCEMENT, "The regulator fined Acme."),
                new EventTypeExample("emergency.json", EventType.FIRE, "A fire damaged the Acme factory in Berlin."));
    }

    private record EventTypeExample(String resource, EventType expectedType, String segmentText) {}

    private record EventTypeExampleResponse(List<EventMentionDraft> eventMentions) {}
}
