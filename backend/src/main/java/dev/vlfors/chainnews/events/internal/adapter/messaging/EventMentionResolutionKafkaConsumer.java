package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.application.ConsumedEvent;
import dev.vlfors.chainnews.events.internal.application.IdempotentEventProcessor;
import dev.vlfors.chainnews.events.internal.application.event.EventMentionResolutionRequested;
import dev.vlfors.chainnews.events.internal.application.port.ConfirmedIdentityFactsProvider;
import dev.vlfors.chainnews.events.internal.application.resolution.ReconcileProvisionalEvents;
import dev.vlfors.chainnews.events.internal.application.resolution.ResolveEventMention;
import dev.vlfors.chainnews.events.internal.application.resolution.ResolveEventMentionCommand;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import tools.jackson.databind.ObjectMapper;

import java.util.Objects;

/** Kafka entry point for durable, idempotent mention resolution. */
final class EventMentionResolutionKafkaConsumer {

    private final ObjectMapper objectMapper;
    private final IdempotentEventProcessor eventProcessor;
    private final ResolveEventMention resolver;
    private final ConfirmedIdentityFactsProvider identityFactsProvider;
    private final EventResolutionMessagingProperties properties;
    private final EventResolutionProcessingVersion processingVersion;
    /** REL-66: runs after the resolution committed; null disables reconciliation. */
    private ReconcileProvisionalEvents reconciler;

    private static final Logger LOG = LoggerFactory.getLogger(EventMentionResolutionKafkaConsumer.class);

    EventMentionResolutionKafkaConsumer(
            ObjectMapper objectMapper,
            IdempotentEventProcessor eventProcessor,
            ResolveEventMention resolver,
            ConfirmedIdentityFactsProvider identityFactsProvider,
            EventResolutionMessagingProperties properties,
            EventResolutionProcessingVersion processingVersion) {
        this.objectMapper = objectMapper;
        this.eventProcessor = eventProcessor;
        this.resolver = resolver;
        this.identityFactsProvider = identityFactsProvider;
        this.properties = properties;
        this.processingVersion = processingVersion;
    }

    EventMentionResolutionKafkaConsumer(
            ObjectMapper objectMapper,
            IdempotentEventProcessor eventProcessor,
            ResolveEventMention resolver,
            ConfirmedIdentityFactsProvider identityFactsProvider,
            EventResolutionMessagingProperties properties) {
        this(
                objectMapper,
                eventProcessor,
                resolver,
                identityFactsProvider,
                properties,
                new EventResolutionProcessingVersion(properties.processingVersion()));
    }

    @KafkaListener(
            topics = "${chainnews.events.resolution.messaging.topic:event-mention.resolution-requested.v1}",
            groupId = "${chainnews.events.resolution.messaging.consumer-name:event-mention-resolution-v1}",
            containerFactory = "eventResolutionKafkaListenerContainerFactory")
    void consume(String payload) {
        var request = objectMapper.readValue(payload, EventMentionResolutionRequested.class);
        if (request.schemaVersion() < 1
                || request.schemaVersion() > EventMentionResolutionRequested.CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException(
                    "Unsupported EventMention resolution request schema: " + request.schemaVersion());
        }
        var processed = eventProcessor.process(
                new ConsumedEvent(
                        properties.consumerName(), request.eventId(), EventMentionResolutionRequested.EVENT_TYPE),
                () -> resolver.execute(new ResolveEventMentionCommand(
                        request.mentionId(),
                        processingVersion.value(),
                        Objects.requireNonNull(
                                identityFactsProvider.findForMention(request.mentionId()),
                                "identityFactsProvider result must not be null"),
                        false,
                        request.correlationId(),
                        request.eventId())));
        if (processed && reconciler != null) {
            // Best effort: a failure leaves the earlier provisional Event as it is, never the resolution itself.
            try {
                reconciler.afterResolution(request.mentionId(), processingVersion.value(), request.correlationId());
            } catch (RuntimeException failure) {
                LOG.warn(
                        "event reconciliation failed mentionId={} error={}",
                        request.mentionId(),
                        failure.getClass().getSimpleName());
            }
        }
    }

    EventMentionResolutionKafkaConsumer withReconciliation(ReconcileProvisionalEvents reconciler) {
        this.reconciler = reconciler;
        return this;
    }
}
