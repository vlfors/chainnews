package dev.vlfors.chainnews.causality.internal.adapter.messaging;

import dev.vlfors.chainnews.candidates.targetsets.CandidateTargetSet;
import dev.vlfors.chainnews.causality.internal.application.analysis.CausalityContractException;
import dev.vlfors.chainnews.causality.internal.application.analysis.GroupOrigin;
import dev.vlfors.chainnews.causality.internal.application.analysis.HypothesisBinding;
import dev.vlfors.chainnews.causality.internal.application.analysis.LifecycleChange;
import dev.vlfors.chainnews.causality.internal.application.analysis.RegisterCandidateInput;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

/**
 * Consumes the candidate lifecycle, target-set manifest and hypothesis registration contracts
 * through one inbox path.
 */
@Component
@ConditionalOnProperty(prefix = "chainnews.causality", name = "enabled", havingValue = "true", matchIfMissing = true)
class CausalCandidateConsumer {
    private final RegisterCandidateInput register;
    private final ObjectMapper objectMapper;
    private final ObjectReader lifecycleReader;
    private final ObjectReader bindingReader;

    CausalCandidateConsumer(RegisterCandidateInput register, ObjectMapper objectMapper) {
        this.register = register;
        this.objectMapper = objectMapper;
        this.lifecycleReader = objectMapper
                .readerFor(CandidateLifecycleMessage.class)
                .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        this.bindingReader = objectMapper
                .readerFor(HypothesisRegisteredMessage.class)
                .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    @KafkaListener(
            topics = "${chainnews.causality.messaging.hypothesis-topic:relation-hypothesis.registered.v1}",
            groupId = "${chainnews.causality.messaging.consumer-name:chainnews-causality-v1}",
            containerFactory = "causalityKafkaListenerContainerFactory")
    void hypothesisRegistered(String payload) {
        HypothesisRegisteredMessage message = bindingReader.readValue(payload);
        if (message.messageId() == null
                || message.schemaVersion() == null
                || message.schemaVersion() != 1
                || message.candidateLifecycleVersion() == null
                || message.targetGeneration() == null) {
            throw new CausalityContractException("unsupported hypothesis registration message");
        }
        HypothesisBinding binding;
        try {
            binding = new HypothesisBinding(
                    message.hypothesisId(),
                    message.candidateId(),
                    message.candidateLifecycleVersion(),
                    message.evaluationFingerprint(),
                    message.runId(),
                    message.targetGeneration(),
                    message.sourceEventId(),
                    message.targetEventId(),
                    message.relationFamily(),
                    message.discoveryFingerprint());
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw new CausalityContractException("invalid hypothesis registration message");
        }
        register.binding(binding, message.messageId());
    }

    @KafkaListener(
            topics = "${chainnews.causality.messaging.manifest-topic:" + CandidateTargetSet.TOPIC + "}",
            groupId = "${chainnews.causality.messaging.consumer-name:chainnews-causality-v1}",
            containerFactory = "causalityKafkaListenerContainerFactory")
    void manifest(String payload) {
        var manifest = objectMapper.readValue(payload, CandidateTargetSet.class);
        if (manifest.messageId() == null) throw new CausalityContractException("manifest messageId is required");
        register.manifest(TargetSetMapper.map(manifest), GroupOrigin.ONLINE, manifest.messageId());
    }

    @KafkaListener(
            topics = "${chainnews.causality.messaging.selected-topic:causal-candidate.selected.v1}",
            groupId = "${chainnews.causality.messaging.consumer-name:chainnews-causality-v1}",
            containerFactory = "causalityKafkaListenerContainerFactory")
    void selected(String payload) {
        lifecycle(payload, LifecycleChange.Type.SELECTED);
    }

    @KafkaListener(
            topics = "${chainnews.causality.messaging.invalidated-topic:causal-candidate.invalidated.v1}",
            groupId = "${chainnews.causality.messaging.consumer-name:chainnews-causality-v1}",
            containerFactory = "causalityKafkaListenerContainerFactory")
    void invalidated(String payload) {
        lifecycle(payload, LifecycleChange.Type.INVALIDATED);
    }

    private void lifecycle(String payload, LifecycleChange.Type type) {
        CandidateLifecycleMessage message = lifecycleReader.readValue(payload);
        if (message.messageId() == null
                || message.schemaVersion() == null
                || message.schemaVersion() != 1
                || message.lifecycleVersion() == null) {
            throw new CausalityContractException("unsupported candidate lifecycle message");
        }
        LifecycleChange change;
        try {
            change = new LifecycleChange(
                    type,
                    message.candidateId(),
                    message.sourceEventId(),
                    message.targetEventId(),
                    message.lifecycleVersion(),
                    message.evaluationFingerprint());
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw new CausalityContractException("invalid candidate lifecycle message");
        }
        register.lifecycle(change, message.messageId());
    }
}
