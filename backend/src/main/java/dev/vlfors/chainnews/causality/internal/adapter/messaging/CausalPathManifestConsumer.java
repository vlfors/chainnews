package dev.vlfors.chainnews.causality.internal.adapter.messaging;

import dev.vlfors.chainnews.candidates.targetsets.CandidateTargetSet;
import dev.vlfors.chainnews.causality.causalpaths.CausalPathOrchestration;
import dev.vlfors.chainnews.causality.causalpaths.CausalPathRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(
        prefix = "chainnews.causality.mediated-path-orchestration",
        name = {"enabled", "manifest-enabled"},
        havingValue = "true")
class CausalPathManifestConsumer {
    private final CausalPathOrchestration workflow;
    private final ObjectMapper json;

    CausalPathManifestConsumer(CausalPathOrchestration workflow, ObjectMapper json) {
        this.workflow = workflow;
        this.json = json;
    }

    @KafkaListener(
            topics = "${chainnews.causality.messaging.manifest-topic:" + CandidateTargetSet.TOPIC + "}",
            groupId = "${chainnews.causality.mediated-path-orchestration.consumer-name:chainnews-causal-paths-v1}",
            containerFactory = "causalityKafkaListenerContainerFactory")
    void manifest(String payload) {
        var manifest = json.readValue(payload, CandidateTargetSet.class);
        for (var pair : manifest.pairs()) {
            workflow.schedule(new CausalPathRequest(
                    manifest.runId(),
                    new CausalPathRequest.Endpoint(
                            pair.sourceEventId(), pair.sourceEventFactsVersion(), pair.sourceMembershipVersion()),
                    new CausalPathRequest.Endpoint(
                            manifest.targetEventId(),
                            manifest.targetEventFactsVersion(),
                            manifest.targetMembershipVersion()),
                    manifest.materialFingerprint(pair),
                    manifest.correlationId(),
                    manifest.messageId()));
        }
    }
}
