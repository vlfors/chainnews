package dev.vlfors.chainnews.candidates.internal.adapter.messaging;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateClaimLinkStore;
import dev.vlfors.chainnews.events.relationclaims.EventRelationClaimLinkChanged;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(prefix = "chainnews.candidates", name = "enabled", havingValue = "true", matchIfMissing = true)
class EventRelationClaimLinkConsumer {
    private final CandidateClaimLinkStore store;
    private final ObjectMapper objectMapper;

    EventRelationClaimLinkConsumer(CandidateClaimLinkStore store, ObjectMapper objectMapper) {
        this.store = store;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(
            topics = "${chainnews.candidates.messaging.claim-topic:" + EventRelationClaimLinkChanged.TOPIC + "}",
            groupId = "${chainnews.candidates.messaging.consumer-name:chainnews-candidates-v1}",
            containerFactory = "candidateKafkaListenerContainerFactory")
    void consume(String payload) {
        var message = objectMapper.readValue(payload, EventRelationClaimLinkChanged.class);
        store.apply(message.messageId(), map(message));
    }

    static CandidateClaimLinkStore.ClaimLink map(EventRelationClaimLinkChanged message) {
        if (message.schemaVersion() != EventRelationClaimLinkChanged.CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("unsupported relation claim link schema");
        }
        var active = message.status() == EventRelationClaimLinkChanged.Status.ACTIVE;
        return new CandidateClaimLinkStore.ClaimLink(
                message.linkId(),
                message.causeEventId(),
                message.effectEventId(),
                message.version(),
                active,
                active ? message.strongestKind() : null,
                message.publisherCount(),
                message.linkFingerprint());
    }
}
