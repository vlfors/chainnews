package dev.vlfors.chainnews.candidates.internal.adapter.messaging;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateMentionAssignmentStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSemanticHypothesisStore;
import dev.vlfors.chainnews.events.assignments.EventAssignmentState;
import dev.vlfors.chainnews.events.assignments.EventMentionAssignmentChanged;
import dev.vlfors.chainnews.events.causalendpoints.CausalEndpointDiscoveryReader;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateTypePolicy;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

@Component
@ConditionalOnProperty(prefix = "chainnews.candidates", name = "enabled", havingValue = "true", matchIfMissing = true)
class EventMentionAssignmentConsumer {
    private static final int MAX_OPEN_IMPACT_SELECTION = 20;
    private final CandidateMentionAssignmentStore store;
    private final CandidateSemanticHypothesisStore semanticStore;
    private final CausalEndpointDiscoveryReader discovery;
    private final ObjectMapper objectMapper;
    private final boolean semanticEnabled;
    private final int semanticLimit;
    private final int semanticAuditLimit;
    private final double minimumSimilarity;
    private final boolean impactEnabled;
    private final int impactLimit;
    private final int impactAuditLimit;
    private final CandidateTypePolicy typePolicy;

    EventMentionAssignmentConsumer(
            CandidateMentionAssignmentStore store,
            CandidateSemanticHypothesisStore semanticStore,
            CausalEndpointDiscoveryReader discovery,
            ObjectMapper objectMapper,
            @Value("${chainnews.candidates.semantic-open-endpoints-enabled:true}") boolean semanticEnabled,
            @Value("${chainnews.candidates.semantic-open-endpoints-limit:4}") int semanticLimit,
            @Value("${chainnews.candidates.semantic-open-endpoints-audit-limit:100}") int semanticAuditLimit,
            @Value("${chainnews.candidates.semantic-open-endpoints-minimum-similarity:0.75}") double minimumSimilarity,
            @Value("${chainnews.candidates.impact-exposure-enabled:false}") boolean impactEnabled,
            @Value("${chainnews.candidates.impact-exposure-quota:0}") int impactLimit,
            @Value("${chainnews.candidates.impact-exposure-top-n:50}") int impactAuditLimit,
            CandidateTypePolicy typePolicy) {
        this.store = store;
        this.semanticStore = semanticStore;
        this.discovery = discovery;
        this.objectMapper = objectMapper;
        this.semanticEnabled = semanticEnabled;
        this.semanticLimit = semanticLimit;
        this.semanticAuditLimit = semanticAuditLimit;
        this.minimumSimilarity = minimumSimilarity;
        this.impactEnabled = impactEnabled;
        this.impactLimit = Math.min(impactLimit, MAX_OPEN_IMPACT_SELECTION);
        this.impactAuditLimit = impactAuditLimit;
        this.typePolicy = typePolicy;
    }

    @KafkaListener(
            topics = "${chainnews.candidates.messaging.assignment-topic:" + EventMentionAssignmentChanged.TOPIC + "}",
            groupId = "${chainnews.candidates.messaging.consumer-name:chainnews-candidates-v1}",
            containerFactory = "candidateKafkaListenerContainerFactory")
    void consume(String payload) {
        var message = objectMapper.readValue(payload, EventMentionAssignmentChanged.class);
        if (message.schemaVersion() != EventMentionAssignmentChanged.CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("unsupported assignment schema");
        }
        var outcome = store.apply(message.messageId(), message);
        if (semanticEnabled
                && outcome != CandidateMentionAssignmentStore.Outcome.DUPLICATE
                && outcome != CandidateMentionAssignmentStore.Outcome.STALE) {
            var search = discovery.semantic(message.mentionId(), semanticAuditLimit, minimumSimilarity);
            semanticStore.apply(
                    message.messageId(),
                    search,
                    semanticLimit,
                    minimumSimilarity,
                    message.correlationId(),
                    message.messageId(),
                    message.occurredAt());
        }
        // Canonical Events already use the regular impact/exposure channel. This branch exists only so a
        // mapped mention that could not bind to an Event is not lost or forced through text similarity.
        if (impactEnabled
                && impactLimit > 0
                && impactAuditLimit > 0
                && message.state() == EventAssignmentState.UNASSIGNED
                && outcome != CandidateMentionAssignmentStore.Outcome.DUPLICATE
                && outcome != CandidateMentionAssignmentStore.Outcome.STALE) {
            var search = discovery.impact(message.mentionId(), impactAuditLimit, this::impactScore);
            semanticStore.applyImpact(
                    impactRunId(message.messageId()),
                    search,
                    impactLimit,
                    message.correlationId(),
                    message.messageId(),
                    message.occurredAt());
        }
    }

    private double impactScore(String causeType, String effectType) {
        try {
            return typePolicy.score(CandidateEventType.valueOf(causeType), CandidateEventType.valueOf(effectType));
        } catch (IllegalArgumentException unsupportedType) {
            return 0.0;
        }
    }

    private static UUID impactRunId(UUID messageId) {
        return UUID.nameUUIDFromBytes(("open-impact-run-v1|" + messageId).getBytes(StandardCharsets.UTF_8));
    }
}
