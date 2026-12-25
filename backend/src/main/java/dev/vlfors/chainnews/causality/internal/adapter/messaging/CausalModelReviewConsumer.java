package dev.vlfors.chainnews.causality.internal.adapter.messaging;

import dev.vlfors.chainnews.causality.internal.application.analysis.CausalityContractException;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewRequest;
import dev.vlfors.chainnews.causality.internal.application.analysis.RegisterModelReviewRequest;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

/** Receives validation defers before a paid Terra call; this inbox is replay-safe. */
@Component
@ConditionalOnProperty(prefix = "chainnews.causality", name = "enabled", havingValue = "true", matchIfMissing = true)
class CausalModelReviewConsumer {
    private final RegisterModelReviewRequest register;
    private final ObjectMapper objectMapper;
    private final ObjectReader reader;

    CausalModelReviewConsumer(RegisterModelReviewRequest register, ObjectMapper objectMapper) {
        this.register = register;
        this.objectMapper = objectMapper;
        this.reader = objectMapper
                .readerFor(ModelReviewRequestedMessage.class)
                .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    @KafkaListener(
            topics = "${chainnews.causality.messaging.model-review-topic:causal-model-review.requested.v1}",
            groupId = "${chainnews.causality.messaging.consumer-name:chainnews-causality-v1}",
            containerFactory = "causalityKafkaListenerContainerFactory")
    void reviewRequested(String payload) {
        ModelReviewRequestedMessage message = reader.readValue(payload);
        if (message.messageId() == null
                || message.schemaVersion() == null
                || message.schemaVersion() != 1
                || message.decisionVersion() == null
                || message.targetGeneration() == null
                || message.reasonCodes() == null
                || message.verificationReport() == null
                || message.correlationId() == null
                || message.causationId() == null) {
            throw new CausalityContractException("unsupported model review request");
        }
        try {
            var request = new ModelReviewRequest(
                    message.messageId(),
                    message.decisionId(),
                    message.hypothesisId(),
                    message.analysisId(),
                    message.candidateId(),
                    message.sourceEventId(),
                    message.targetEventId(),
                    null,
                    message.inputFingerprint(),
                    CausalModelTier.TERRA,
                    message.reasonCodes(),
                    message.requestedAt(),
                    message.correlationId(),
                    message.causationId());
            register.register(request, objectMapper.writeValueAsString(message.verificationReport()));
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw new CausalityContractException("invalid model review request");
        }
    }
}
