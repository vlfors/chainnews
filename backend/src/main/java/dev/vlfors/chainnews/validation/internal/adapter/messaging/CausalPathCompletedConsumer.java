package dev.vlfors.chainnews.validation.internal.adapter.messaging;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathCompleted;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;
import dev.vlfors.chainnews.validation.internal.application.ValidationContractException;
import dev.vlfors.chainnews.validation.internal.application.port.MediatedCausalPathStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;

/** Materializes a completed production workflow into the single REL-130 path ledger. */
@Component
@ConditionalOnProperty(prefix = "chainnews.validation", name = "mediated-paths-enabled", havingValue = "true")
class CausalPathCompletedConsumer {
    private final MediatedCausalPathStore paths;
    private final ObjectMapper json;

    CausalPathCompletedConsumer(MediatedCausalPathStore paths, ObjectMapper json) {
        this.paths = paths;
        this.json = json;
    }

    @KafkaListener(
            topics = CausalPathCompleted.TOPIC,
            groupId = "${chainnews.validation.messaging.consumer-name:chainnews-validation-v1}",
            containerFactory = "validationKafkaListenerContainerFactory")
    void completed(String payload) {
        CausalPathCompleted message;
        try {
            message = json.readValue(payload, CausalPathCompleted.class);
        } catch (RuntimeException invalid) {
            throw new ValidationContractException("invalid causal path completion");
        }
        var steps = new ArrayList<MediatedCausalPath.Step>();
        for (int index = 0; index < message.steps().size(); index++) {
            var step = message.steps().get(index);
            if (step.position() != index + 1) throw new ValidationContractException("causal path steps are unordered");
            var cause = index == 0 ? MediatedCausalPath.SOURCE : "EVENT:" + step.causeEventId();
            var effect =
                    index == message.steps().size() - 1 ? MediatedCausalPath.TARGET : "EVENT:" + step.effectEventId();
            steps.add(new MediatedCausalPath.Step(
                    step.position(),
                    cause,
                    effect,
                    MediatedCausalPath.Proposition.capture(
                            "CAUSES_OR_CONTRIBUTES_TO",
                            "POSITIVE",
                            "ASSERTED",
                            "Independently reviewed transition " + step.causeEventId() + " -> " + step.effectEventId()),
                    step.evidenceIds(),
                    MediatedCausalPath.Basis.CASE_EVIDENCE));
        }
        try {
            var path = MediatedCausalPath.capture(
                    message.pathId(),
                    message.pathVersion(),
                    message.sourceEventId(),
                    message.targetEventId(),
                    MediatedCausalPath.Mediation.MEDIATED,
                    MediatedCausalPath.Status.valueOf(message.status().name()),
                    steps,
                    message.completedAt());
            paths.saveWorkflowPath(path, message.steps());
        } catch (IllegalArgumentException invalid) {
            throw new ValidationContractException("invalid causal path completion detail");
        }
    }
}
