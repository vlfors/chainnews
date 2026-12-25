package dev.vlfors.chainnews.validation.internal.adapter.messaging;

import dev.vlfors.chainnews.causality.analysisresults.OpenHypothesisInvalidated;
import dev.vlfors.chainnews.validation.internal.application.hypothesis.InvalidateOpenHypothesis;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(prefix = "chainnews.validation", name = "enabled", havingValue = "true", matchIfMissing = true)
class OpenHypothesisInvalidatedConsumer {
    private final InvalidateOpenHypothesis invalidate;
    private final ObjectMapper json;

    OpenHypothesisInvalidatedConsumer(InvalidateOpenHypothesis invalidate, ObjectMapper json) {
        this.invalidate = invalidate;
        this.json = json;
    }

    @KafkaListener(
            topics = "${chainnews.validation.messaging.open-hypothesis-invalidated-topic:"
                    + OpenHypothesisInvalidated.TOPIC + "}",
            groupId = "${chainnews.validation.messaging.consumer-name:chainnews-validation-v1}",
            containerFactory = "validationKafkaListenerContainerFactory")
    void consume(String payload) {
        invalidate.apply(json.readValue(payload, OpenHypothesisInvalidated.class));
    }
}
