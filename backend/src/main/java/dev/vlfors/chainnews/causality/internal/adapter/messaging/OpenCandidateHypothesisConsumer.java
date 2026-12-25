package dev.vlfors.chainnews.causality.internal.adapter.messaging;

import dev.vlfors.chainnews.candidates.targetsets.CandidateOpenHypothesisChanged;
import dev.vlfors.chainnews.causality.internal.application.port.OpenCandidateIntakeStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(prefix = "chainnews.causality", name = "enabled", havingValue = "true", matchIfMissing = true)
class OpenCandidateHypothesisConsumer {
    private final OpenCandidateIntakeStore store;
    private final ObjectMapper objectMapper;

    OpenCandidateHypothesisConsumer(OpenCandidateIntakeStore store, ObjectMapper objectMapper) {
        this.store = store;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(
            topics = "${chainnews.causality.messaging.open-candidate-topic:" + CandidateOpenHypothesisChanged.TOPIC
                    + "}",
            groupId = "${chainnews.causality.messaging.consumer-name:chainnews-causality-v1}",
            containerFactory = "causalityKafkaListenerContainerFactory")
    void consume(String payload) {
        store.apply(objectMapper.readValue(payload, CandidateOpenHypothesisChanged.class));
    }
}
