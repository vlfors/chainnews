package dev.vlfors.chainnews.candidates.internal.adapter.messaging;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePendingPropositionStore;
import dev.vlfors.chainnews.events.relationclaims.EventRelationPropositionPendingChanged;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(prefix = "chainnews.candidates", name = "enabled", havingValue = "true", matchIfMissing = true)
class EventRelationPropositionPendingConsumer {
    private final CandidatePendingPropositionStore store;
    private final ObjectMapper objectMapper;

    EventRelationPropositionPendingConsumer(CandidatePendingPropositionStore store, ObjectMapper objectMapper) {
        this.store = store;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(
            topics = "${chainnews.candidates.messaging.pending-proposition-topic:"
                    + EventRelationPropositionPendingChanged.TOPIC + "}",
            groupId = "${chainnews.candidates.messaging.consumer-name:chainnews-candidates-v1}",
            containerFactory = "candidateKafkaListenerContainerFactory")
    void consume(String payload) {
        var message = objectMapper.readValue(payload, EventRelationPropositionPendingChanged.class);
        if (message.schemaVersion() != EventRelationPropositionPendingChanged.CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("unsupported pending proposition schema");
        }
        store.apply(
                message.messageId(),
                new CandidatePendingPropositionStore.PendingBinding(
                        message.bindingId(),
                        message.propositionId(),
                        message.status(),
                        message.resolvedEventId(),
                        message.unresolvedMentionId(),
                        message.unresolvedSide(),
                        message.admissibleEventIds(),
                        message.fingerprint(),
                        message.version()));
    }
}
