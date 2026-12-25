package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.application.IdempotentEventProcessor;
import dev.vlfors.chainnews.events.internal.application.event.EventMentionResolutionRequested;
import dev.vlfors.chainnews.events.internal.application.resolution.ResolveEventMention;
import dev.vlfors.chainnews.events.internal.application.resolution.ResolveEventMentionCommand;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class EventMentionResolutionKafkaConsumerTest {

    private static final Instant NOW = Instant.parse("2026-10-25T12:00:00Z");

    @Test
    void usesCurrentVersionWhenAQueuedRequestCarriesAnOlderVersion() {
        var claimedEvents = new HashSet<UUID>();
        var resolver = mock(ResolveEventMention.class);
        var properties = new EventResolutionMessagingProperties(true, null, null, "current-v1", null);
        var consumer = new EventMentionResolutionKafkaConsumer(
                new ObjectMapper(),
                new IdempotentEventProcessor(
                        (event, processedAt) -> claimedEvents.add(event.eventId()), Clock.fixed(NOW, ZoneOffset.UTC)),
                resolver,
                ignored -> new ConfirmedIdentityFacts("entity-resolution-v1", Map.of(), Set.of()),
                properties);
        var request = new EventMentionResolutionRequested(
                UUID.randomUUID(),
                UUID.randomUUID(),
                NOW,
                EventMentionResolutionRequested.CURRENT_SCHEMA_VERSION,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "reprocessing-v2");

        consumer.consume(new ObjectMapper().writeValueAsString(request));

        var command = ArgumentCaptor.forClass(ResolveEventMentionCommand.class);
        verify(resolver).execute(command.capture());
        assertThat(command.getValue().processingVersion()).isEqualTo("current-v1");
    }

    @Test
    void resolvesEachOutboxEventAtMostOnce() {
        var claimedEvents = new HashSet<UUID>();
        var eventProcessor = new IdempotentEventProcessor(
                (event, processedAt) -> claimedEvents.add(event.eventId()), Clock.fixed(NOW, ZoneOffset.UTC));
        var resolver = mock(ResolveEventMention.class);
        var identities = new ConfirmedIdentityFacts("entity-resolution-v1", Map.of(), Set.of());
        var properties = new EventResolutionMessagingProperties(
                true, "resolution-topic", "resolution-consumer", "processing-v7", null);
        var consumer = new EventMentionResolutionKafkaConsumer(
                new ObjectMapper(), eventProcessor, resolver, ignored -> identities, properties);
        var request = new EventMentionResolutionRequested(
                UUID.randomUUID(),
                UUID.randomUUID(),
                NOW,
                EventMentionResolutionRequested.CURRENT_SCHEMA_VERSION,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID());
        var payload = new ObjectMapper().writeValueAsString(request);

        consumer.consume(payload);
        consumer.consume(payload);

        var command = ArgumentCaptor.forClass(ResolveEventMentionCommand.class);
        verify(resolver, times(1)).execute(command.capture());
        assertThat(command.getValue().mentionId()).isEqualTo(request.mentionId());
        assertThat(command.getValue().processingVersion()).isEqualTo("processing-v7");
        assertThat(command.getValue().confirmedIdentities()).isSameAs(identities);
        assertThat(command.getValue().correlationId()).isEqualTo(request.correlationId());
        assertThat(command.getValue().causationId()).isEqualTo(request.eventId());
    }

    @Test
    void propagatesTechnicalFailureToKafkaErrorHandler() {
        var eventProcessor =
                new IdempotentEventProcessor((event, processedAt) -> true, Clock.fixed(NOW, ZoneOffset.UTC));
        var resolver = mock(ResolveEventMention.class);
        var failure = new IllegalStateException("retrieval unavailable");
        doThrow(failure).when(resolver).execute(any());
        var consumer = new EventMentionResolutionKafkaConsumer(
                new ObjectMapper(),
                eventProcessor,
                resolver,
                ignored -> new ConfirmedIdentityFacts("entity-resolution-v1", Map.of(), Set.of()),
                new EventResolutionMessagingProperties(
                        true, "resolution-topic", "resolution-consumer", "processing-v7", null));
        var request = new EventMentionResolutionRequested(
                UUID.randomUUID(),
                UUID.randomUUID(),
                NOW,
                EventMentionResolutionRequested.CURRENT_SCHEMA_VERSION,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID());

        assertThatThrownBy(() -> consumer.consume(new ObjectMapper().writeValueAsString(request)))
                .isSameAs(failure);
    }
}
