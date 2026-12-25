package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.application.IdempotentEventProcessor;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractPersistedArticleEvents;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractorMetadata;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class ArticleReextractionKafkaConsumerTest {

    private static final Instant NOW = Instant.parse("2026-10-26T12:00:00Z");

    @Test
    void reextractsEachRequestAtMostOnce() {
        var extraction = mock(ExtractPersistedArticleEvents.class);
        var consumer = consumer(new HashSet<>(), extraction);
        var message = message(ArticleReextractionRequestedMessage.CURRENT_SCHEMA_VERSION);
        var payload = new ObjectMapper().writeValueAsString(message);

        consumer.consume(payload);
        consumer.consume(payload);

        verify(extraction, times(1)).reextract(message.articleId(), message.eventId(), message.supersededRunId());
        verify(extraction, never()).execute(any(), any());
    }

    @Test
    void rejectsUnsupportedSchemaBeforeClaimingInboxEvent() {
        var claimed = new HashSet<UUID>();
        var extraction = mock(ExtractPersistedArticleEvents.class);

        assertThatThrownBy(
                        () -> consumer(claimed, extraction).consume(new ObjectMapper().writeValueAsString(message(2))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported article re-extraction schema");
        assertThat(claimed).isEmpty();
    }

    @Test
    void reprocessingIsDisabledByDefault() {
        var properties = new EventExtractionReprocessingProperties(null, null, null, null, null, null);

        assertThat(properties.enabled()).isFalse();
        assertThat(properties.batchSize()).isEqualTo(25);
        assertThat(properties.pollInterval()).isEqualTo(Duration.ofMinutes(1));
        assertThat(properties.initialDelay()).isEqualTo(Duration.ofSeconds(30));
        assertThat(properties.topic()).isEqualTo("article.reextraction-requested.v1");
        assertThat(properties.consumerName()).isEqualTo("article-event-reextraction-v1");
    }

    @Test
    void fingerprintChangesWithAnyExtractionVersion() {
        var first = ExtractionFingerprint.current(
                new EventExtractorMetadata("adapter-v1", "prompt-v1+repair-v1", "schema-v1", "model", "repair-v1"));
        var repairChanged = ExtractionFingerprint.current(
                new EventExtractorMetadata("adapter-v1", "prompt-v1+repair-v2", "schema-v1", "model", "repair-v2"));

        assertThat(first.id())
                .isEqualTo(ExtractionFingerprint.current(new EventExtractorMetadata(
                                "adapter-v1", "prompt-v1+repair-v1", "schema-v1", "model", "repair-v1"))
                        .id());
        assertThat(first.id()).isNotEqualTo(repairChanged.id());
        assertThat(ArticleReextractionRequestedMessage.eventType(first))
                .startsWith("article.reextraction-requested.")
                .hasSizeLessThanOrEqualTo(100);
    }

    private static ArticleReextractionKafkaConsumer consumer(
            HashSet<UUID> claimedEvents, ExtractPersistedArticleEvents extraction) {
        return new ArticleReextractionKafkaConsumer(
                new ObjectMapper(),
                new IdempotentEventProcessor(
                        (event, processedAt) -> claimedEvents.add(event.eventId()), Clock.fixed(NOW, ZoneOffset.UTC)),
                extraction,
                new EventExtractionReprocessingProperties(null, null, null, null, null, null));
    }

    private static ArticleReextractionRequestedMessage message(int schemaVersion) {
        var runId = UUID.randomUUID();
        return new ArticleReextractionRequestedMessage(
                UUID.randomUUID(), runId, runId, NOW, schemaVersion, UUID.randomUUID(), runId, UUID.randomUUID());
    }
}
