package dev.vlfors.chainnews.candidates.internal.adapter.messaging;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateOpenHypothesisStore;
import dev.vlfors.chainnews.events.causalendpoints.OpenCausalPropositionChanged;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(prefix = "chainnews.candidates", name = "enabled", havingValue = "true", matchIfMissing = true)
class OpenCausalPropositionConsumer {
    private final CandidateOpenHypothesisStore store;
    private final ObjectMapper objectMapper;

    OpenCausalPropositionConsumer(CandidateOpenHypothesisStore store, ObjectMapper objectMapper) {
        this.store = store;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(
            topics = "${chainnews.candidates.messaging.open-proposition-topic:" + OpenCausalPropositionChanged.TOPIC
                    + "}",
            groupId = "${chainnews.candidates.messaging.consumer-name:chainnews-candidates-v1}",
            containerFactory = "candidateKafkaListenerContainerFactory")
    void consume(String payload) {
        store.apply(objectMapper.readValue(payload, OpenCausalPropositionChanged.class));
    }
}
