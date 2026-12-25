package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.application.extraction.ArticleForExtraction;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegmenter;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraftConverter;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionValidator;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractArticleEvents;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "CHAINNEWS_RUN_OPENROUTER_SMOKE", matches = "(?i)true")
class OpenRouterEventExtractionSmokeIT {

    private static final String DEFAULT_MODEL = "openai/gpt-5.6-luna";

    @Test
    void extractsOneEventAndAcceptsAnArticleWithoutEvents() {
        var model = environment("CHAINNEWS_EVENT_EXTRACTION_MODEL", DEFAULT_MODEL);
        var extraction = new EventExtractionProperties(true, model, Duration.ofSeconds(60), 1);
        var openRouter = new OpenRouterProperties(
                environment("CHAINNEWS_OPENROUTER_BASE_URL", OpenRouterProperties.DEFAULT_BASE_URL),
                requiredEnvironment("CHAINNEWS_OPENROUTER_API_KEY"));
        var chatModel = new OpenRouterChatModelConfiguration().openRouterChatModel(extraction, openRouter);
        var objectMapper = new ObjectMapper();
        var extractor = new SpringAiEventExtractor(
                chatModel,
                new EventExtractionPromptFactory(objectMapper),
                new EventExtractionResponseDecoder(new EventExtractionJsonSchemaValidator(objectMapper), objectMapper),
                new RequiredRoleRepairPromptFactory(objectMapper, new EventExtractionPromptFactory(objectMapper)),
                new RequiredRoleRepairResponseDecoder(objectMapper),
                model);
        var flow = new ExtractArticleEvents(
                new ArticleSegmenter(), extractor, new EventMentionDraftConverter(new EventMentionValidator()));

        var eventArticle = article("10000000-0000-0000-0000-000000000151", "Acme acquisition", "Acme acquired Beta.");
        var eventResult = flow.execute(eventArticle);

        assertThat(eventResult.mentions()).singleElement().satisfies(mention -> {
            assertThat(mention.type()).isEqualTo(EventType.ACQUISITION);
            assertThat(mention.modality()).isEqualTo(EventModality.OCCURRED);
            assertThat(mention.evidence()).singleElement().satisfies(evidence -> {
                assertThat(evidence.startOffset()).isZero();
                assertThat(evidence.endOffset())
                        .isEqualTo(eventArticle.content().length());
                assertThat(evidence.text()).isEqualTo(eventArticle.content());
            });
        });
        assertThat(eventResult.extractorVersion()).isEqualTo(SpringAiEventExtractor.VERSION);
        assertThat(eventResult.promptVersion()).isEqualTo(EventExtractionPromptFactory.PROMPT_VERSION);
        assertThat(eventResult.schemaVersion()).isEqualTo(SpringAiEventExtractor.SCHEMA_VERSION);
        assertThat(eventResult.model()).isEqualTo(model);

        var noEventResult = flow.execute(article(
                "10000000-0000-0000-0000-000000000152",
                "Company profile",
                "Acme is a privately held company headquartered in London."));

        assertThat(noEventResult.mentions()).isEmpty();
    }

    private static ArticleForExtraction article(String id, String title, String content) {
        return new ArticleForExtraction(
                UUID.fromString(id), title, Instant.parse("2026-10-17T08:00:00Z"), "en", content);
    }

    private static String requiredEnvironment(String name) {
        var value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " must be set");
        }
        return value;
    }

    private static String environment(String name, String defaultValue) {
        var value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value.strip();
    }
}
