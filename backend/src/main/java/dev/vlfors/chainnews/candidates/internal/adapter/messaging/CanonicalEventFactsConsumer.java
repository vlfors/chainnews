package dev.vlfors.chainnews.candidates.internal.adapter.messaging;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateEventFactsStore;
import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFactsChanged;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Component
@ConditionalOnProperty(prefix = "chainnews.candidates", name = "enabled", havingValue = "true", matchIfMissing = true)
class CanonicalEventFactsConsumer {
    private final CandidateEventFactsStore store;
    private final ObjectMapper objectMapper;

    CanonicalEventFactsConsumer(CandidateEventFactsStore store, ObjectMapper objectMapper) {
        this.store = store;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(
            topics = "${chainnews.candidates.messaging.topic:canonical-event.changed.v2}",
            groupId = "${chainnews.candidates.messaging.consumer-name:chainnews-candidates-v1}",
            containerFactory = "candidateKafkaListenerContainerFactory")
    void consume(String payload) {
        var message = objectMapper.readValue(payload, CanonicalEventFactsChanged.class);
        if (message.schemaVersion() != CanonicalEventFactsChanged.CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("unsupported canonical event facts schema");
        }
        store.apply(message.messageId(), CandidateEventFactsMapper.map(message.facts()));
    }
}
