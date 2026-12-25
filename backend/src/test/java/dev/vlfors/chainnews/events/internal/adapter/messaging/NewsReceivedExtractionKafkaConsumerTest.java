package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.application.IdempotentEventProcessor;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractPersistedArticleEvents;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallOutcomeUnknownException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class NewsReceivedExtractionKafkaConsumerTest {

    private static final Instant NOW = Instant.parse("2026-10-26T12:00:00Z");

    @Test
    void extractsEachNewsReceivedEventAtMostOnce() {
        var claimedEvents = new HashSet<UUID>();
        var extraction = mock(ExtractPersistedArticleEvents.class);
        var consumer = consumer(claimedEvents, extraction);
        var message = message(NewsReceivedMessage.CURRENT_SCHEMA_VERSION);
        var payload = new ObjectMapper().writeValueAsString(message);

        consumer.consume(payload);
        consumer.consume(payload);

        verify(extraction, times(1)).execute(message.articleId(), message.eventId());
    }

    @Test
    void rejectsUnsupportedSchemaBeforeClaimingInboxEvent() {
        var claimedEvents = new HashSet<UUID>();
        var extraction = mock(ExtractPersistedArticleEvents.class);
        var consumer = consumer(claimedEvents, extraction);

        assertThatThrownBy(() -> consumer.consume(new ObjectMapper().writeValueAsString(message(2))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported news.received schema");
        verify(extraction, times(0)).execute(ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    @Test
    void propagatesExtractionFailureToKafkaErrorHandler() {
        var claimedEvents = new HashSet<UUID>();
        var extraction = mock(ExtractPersistedArticleEvents.class);
        var message = message(NewsReceivedMessage.CURRENT_SCHEMA_VERSION);
        var failure = new IllegalStateException("model unavailable");
        doThrow(failure).when(extraction).execute(message.articleId(), message.eventId());

        assertThatThrownBy(() ->
                        consumer(claimedEvents, extraction).consume(new ObjectMapper().writeValueAsString(message)))
                .isSameAs(failure);
    }

    @Test
    void unknownPaidOutcomeDefersArticle22AndAcknowledgesDuplicateDelivery() {
        var articleId = UUID.fromString("9c650adf-06c0-4675-9593-fd6c3b8d7b4e");
        var eventId = UUID.fromString("2b98df99-60ab-406c-b909-90940c994edf");
        var message = new NewsReceivedMessage(
                eventId,
                UUID.randomUUID(),
                null,
                NOW,
                NewsReceivedMessage.CURRENT_SCHEMA_VERSION,
                UUID.randomUUID(),
                articleId);
        var claimedEvents = new HashSet<UUID>();
        var extraction = mock(ExtractPersistedArticleEvents.class);
        doThrow(new PaidCallOutcomeUnknownException("OPENAIINVALIDDATAEXCEPTION", null))
                .when(extraction)
                .execute(articleId, eventId);
        var consumer = consumer(claimedEvents, extraction);
        var payload = new ObjectMapper().writeValueAsString(message);

        consumer.consume(payload);
        consumer.consume(payload);

        verify(extraction).execute(articleId, eventId);
        verify(extraction).markPaidOutcomeUnknown(articleId);
        verify(extraction, never())
                .markFailed(ArgumentMatchers.any(), ArgumentMatchers.anyString(), ArgumentMatchers.anyInt());
    }

    private static NewsReceivedExtractionKafkaConsumer consumer(
            HashSet<UUID> claimedEvents, ExtractPersistedArticleEvents extraction) {
        return new NewsReceivedExtractionKafkaConsumer(
                new ObjectMapper(),
                new IdempotentEventProcessor(
                        (event, processedAt) -> claimedEvents.add(event.eventId()), Clock.fixed(NOW, ZoneOffset.UTC)),
                extraction,
                new EventExtractionMessagingProperties(null, null, null));
    }

    private static NewsReceivedMessage message(int schemaVersion) {
        return new NewsReceivedMessage(
                UUID.randomUUID(), UUID.randomUUID(), null, NOW, schemaVersion, UUID.randomUUID(), UUID.randomUUID());
    }
}
