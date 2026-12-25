package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.application.extraction.ArticleForExtraction;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegment;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PropositionPromptTest {
    @Test
    void propositionModeKeepsTheInitialCallEventOnly() {
        var content = "Oil prices jumped after Brent rose.";
        var article = new ArticleForExtraction(
                UUID.randomUUID(), "Oil", Instant.parse("2026-10-15T08:00:00Z"), "EN", content);
        var prompt = new EventExtractionPromptFactory(new ObjectMapper(), true)
                .create(article, List.of(new ArticleSegment("P001", 0, content.length(), content)));

        assertThat(prompt.promptVersion()).isEqualTo(EventExtractionPromptFactory.PROMPT_VERSION);
        assertThat(prompt.systemInstruction())
                .contains("Never return relation claims or explanations in this pass")
                .contains("do not omit an event")
                .doesNotContain("causeKey")
                .doesNotContain("Chronological `after`");
    }
}
