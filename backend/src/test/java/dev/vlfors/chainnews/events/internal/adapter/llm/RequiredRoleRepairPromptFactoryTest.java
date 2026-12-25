package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.application.extraction.ArticleForExtraction;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegmenter;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReferenceDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTimeDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleCompleteness;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleRepairRequest;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class RequiredRoleRepairPromptFactoryTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final EventExtractionPromptFactory extractionPromptFactory = new EventExtractionPromptFactory(objectMapper);
    private final RequiredRoleRepairPromptFactory factory =
            new RequiredRoleRepairPromptFactory(objectMapper, extractionPromptFactory);

    @Test
    void sendsSameSegmentsPreviousMentionsAndOnlyMissingRoles() {
        var article = article();
        var segments = new ArticleSegmenter().segment(article);
        var merger = new EventMentionDraft(
                EventType.MERGER,
                "Acme and Beta agreed to merge",
                EventModality.PLANNED,
                null,
                List.of(new EventArgumentDraft(EventArgumentRole.ORGANIZATION, "Beta", "P001")),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")));
        var request = new RequiredRoleRepairRequest(
                0,
                EventType.MERGER,
                new RequiredRoleCompleteness(Set.of(), Set.of(), Map.of(EventArgumentRole.ORGANIZATION, 2)));

        var prompt = factory.create(article, segments, List.of(merger), List.of(request));

        assertThat(prompt.promptVersion()).isEqualTo("required-role-repair-prompt-v1");
        assertThat(prompt.systemInstruction()).startsWith("# ChainNews Required-Role Repair");
        var input = objectMapper.readTree(prompt.userMessage());
        var expectedArticle = objectMapper
                .readTree(extractionPromptFactory.create(article, segments).userMessage())
                .path("untrustedArticle");
        assertThat(input.path("untrustedArticle")).isEqualTo(expectedArticle);
        var mention = input.path("untrustedExtraction").path("eventMentions").get(0);
        assertThat(mention.path("mentionIndex").asInt()).isZero();
        assertThat(mention.path("modality").asString()).isEqualTo("PLANNED");
        assertThat(mention.path("arguments").get(0).path("value").asString()).isEqualTo("Beta");
        var repair = input.path("repairRequests").get(0);
        assertThat(repair.path("type").asString()).isEqualTo("MERGER");
        assertThat(repair.path("missingAllOfRoles").isEmpty()).isTrue();
        assertThat(repair.path("missingAnyOfRoles").isEmpty()).isTrue();
        assertThat(repair.path("minimumDistinctValues").path("ORGANIZATION").asInt())
                .isEqualTo(2);
    }

    @Test
    void rejectsRequestForUnknownMention() {
        var article = article();
        var request = new RequiredRoleRepairRequest(
                3,
                EventType.MARKET_MOVEMENT,
                new RequiredRoleCompleteness(Set.of(EventArgumentRole.ASSET), Set.of(), Map.of()));

        assertThatIllegalArgumentException()
                .isThrownBy(() ->
                        factory.create(article, new ArticleSegmenter().segment(article), List.of(), List.of(request)));
    }

    @Test
    void retainsAnUnknownNeighbourWhileRepairingAKnownMention() {
        var article = article();
        var known = new EventMentionDraft(
                EventType.MERGER,
                "Acme and Beta agreed to merge",
                EventModality.PLANNED,
                null,
                List.of(),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")));
        var unknown = new EventMentionDraft(
                null,
                "Beta discussed a governance vote",
                EventModality.PLANNED,
                null,
                List.of(),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")),
                "PROTOCOL_GOVERNANCE_VOTE");
        var request = new RequiredRoleRepairRequest(
                0,
                EventType.MERGER,
                new RequiredRoleCompleteness(Set.of(), Set.of(), Map.of(EventArgumentRole.ORGANIZATION, 2)));

        var prompt = factory.create(
                article, new ArticleSegmenter().segment(article), List.of(known, unknown), List.of(request));

        assertThat(objectMapper
                        .readTree(prompt.userMessage())
                        .path("untrustedExtraction")
                        .path("eventMentions")
                        .get(1)
                        .path("type")
                        .asString())
                .isEqualTo("PROTOCOL_GOVERNANCE_VOTE");
    }

    private static ArticleForExtraction article() {
        return new ArticleForExtraction(
                UUID.fromString("10000000-0000-0000-0000-000000000016"),
                "Merger",
                Instant.parse("2026-10-15T08:00:00Z"),
                "en",
                "Acme and Beta agreed to merge.");
    }
}
