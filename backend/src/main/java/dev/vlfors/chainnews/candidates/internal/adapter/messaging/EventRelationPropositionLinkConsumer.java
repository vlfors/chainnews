package dev.vlfors.chainnews.candidates.internal.adapter.messaging;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePropositionLinkStore;
import dev.vlfors.chainnews.events.relationclaims.EventRelationPropositionLinkChanged;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(prefix = "chainnews.candidates", name = "enabled", havingValue = "true", matchIfMissing = true)
class EventRelationPropositionLinkConsumer {
    private final CandidatePropositionLinkStore store;
    private final ObjectMapper objectMapper;

    EventRelationPropositionLinkConsumer(CandidatePropositionLinkStore store, ObjectMapper objectMapper) {
        this.store = store;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(
            topics = "${chainnews.candidates.messaging.proposition-topic:" + EventRelationPropositionLinkChanged.TOPIC
                    + "}",
            groupId = "${chainnews.candidates.messaging.consumer-name:chainnews-candidates-v1}",
            containerFactory = "candidateKafkaListenerContainerFactory")
    void consume(String payload) {
        var message = objectMapper.readValue(payload, EventRelationPropositionLinkChanged.class);
        store.apply(message.messageId(), map(message));
    }

    static CandidatePropositionLinkStore.PropositionLink map(EventRelationPropositionLinkChanged message) {
        if (message.schemaVersion() != EventRelationPropositionLinkChanged.CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("unsupported proposition link schema");
        }
        var active = message.status() == EventRelationPropositionLinkChanged.Status.ACTIVE;
        return new CandidatePropositionLinkStore.PropositionLink(
                message.linkId(),
                message.causeEventId(),
                message.effectEventId(),
                message.version(),
                active,
                active ? message.positiveCount() : 0,
                message.linkFingerprint());
    }
}
