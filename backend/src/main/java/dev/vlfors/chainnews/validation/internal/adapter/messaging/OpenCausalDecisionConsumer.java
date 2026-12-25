package dev.vlfors.chainnews.validation.internal.adapter.messaging;

import dev.vlfors.chainnews.validation.internal.application.ValidationContractException;
import dev.vlfors.chainnews.validation.internal.application.decision.PublishOpenCausalDecision;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

@Component
@ConditionalOnProperty(prefix = "chainnews.validation", name = "enabled", havingValue = "true", matchIfMissing = true)
class OpenCausalDecisionConsumer {
    private final PublishOpenCausalDecision publish;
    private final ObjectReader reader;

    OpenCausalDecisionConsumer(PublishOpenCausalDecision publish, ObjectMapper mapper) {
        this.publish = publish;
        this.reader = mapper.readerFor(OpenCausalDecisionCompletedMessage.class)
                .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    @KafkaListener(
            topics = "${chainnews.validation.messaging.open-decision-topic:causal-open-decision.completed.v1}",
            groupId = "${chainnews.validation.messaging.consumer-name:chainnews-validation-v1}",
            containerFactory = "validationKafkaListenerContainerFactory")
    void completed(String payload) {
        var message = (OpenCausalDecisionCompletedMessage) reader.readValue(payload);
        if (message.messageId() == null
                || !Integer.valueOf(1).equals(message.schemaVersion())
                || message.analysisId() == null
                || message.openHypothesisId() == null) {
            throw new ValidationContractException("invalid open causal decision envelope");
        }
        publish.apply(message.messageId(), message.analysisId(), message.correlationId());
    }
}
