package dev.vlfors.chainnews.validation.internal.adapter.messaging;

import dev.vlfors.chainnews.candidates.targetsets.CandidateTargetSet;
import dev.vlfors.chainnews.validation.internal.adapter.upstream.CandidateTargetSets;
import dev.vlfors.chainnews.validation.internal.application.ValidationContractException;
import dev.vlfors.chainnews.validation.internal.application.decision.DecideCausalAssessment;
import dev.vlfors.chainnews.validation.internal.application.decision.ApplyModelReview;
import dev.vlfors.chainnews.validation.internal.application.decision.FinalVerdictActivation;
import dev.vlfors.chainnews.validation.internal.application.hypothesis.RegisterRelationHypotheses;
import dev.vlfors.chainnews.validation.internal.application.port.AssessmentNotification;
import dev.vlfors.chainnews.validation.internal.domain.RelationType;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

import java.util.List;

/**
 * Transport adapter: validates envelopes and hands them to use cases. It takes no business
 * decision; malformed envelopes are permanent errors for the dead-letter topic.
 */
@Component
@ConditionalOnProperty(prefix = "chainnews.validation", name = "enabled", havingValue = "true", matchIfMissing = true)
class ValidationConsumer {
    private final RegisterRelationHypotheses register;
    private final DecideCausalAssessment decide;
    private final ApplyModelReview modelReview;
    private final ObjectMapper objectMapper;
    private final ObjectReader assessmentReader;
    private final ObjectReader modelReviewReader;
    private final boolean finalVerdictV2;

    /** @deprecated Leaves schema-2 reviews unapplied. The application default applies them. */
    @Deprecated
    ValidationConsumer(
            RegisterRelationHypotheses register,
            DecideCausalAssessment decide,
            ApplyModelReview modelReview,
            ObjectMapper objectMapper) {
        this(register, decide, modelReview, objectMapper, false);
    }

    @Autowired
    ValidationConsumer(
            RegisterRelationHypotheses register,
            DecideCausalAssessment decide,
            ApplyModelReview modelReview,
            ObjectMapper objectMapper,
            @Value("${chainnews.validation.final-verdict-v2-enabled:true}") boolean finalVerdictV2) {
        this.register = register;
        this.decide = decide;
        this.modelReview = modelReview;
        this.objectMapper = objectMapper;
        this.finalVerdictV2 = finalVerdictV2;
        this.assessmentReader = objectMapper
                .readerFor(AssessmentCompletedMessage.class)
                .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        this.modelReviewReader = objectMapper
                .readerFor(ModelReviewCompletedMessage.class)
                .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    @KafkaListener(
            topics = "${chainnews.validation.messaging.target-set-topic:" + CandidateTargetSet.TOPIC + "}",
            groupId = "${chainnews.validation.messaging.consumer-name:chainnews-validation-v1}",
            containerFactory = "validationKafkaListenerContainerFactory")
    void targetSet(String payload) {
        var manifest = objectMapper.readValue(payload, CandidateTargetSet.class);
        if (manifest.messageId() == null) throw new ValidationContractException("target-set messageId is required");
        register.register(CandidateTargetSets.map(manifest));
    }

    @KafkaListener(
            topics = "${chainnews.validation.messaging.assessment-topic:causal-assessment.completed.v2}",
            groupId = "${chainnews.validation.messaging.consumer-name:chainnews-validation-v1}",
            containerFactory = "validationKafkaListenerContainerFactory")
    void assessmentCompleted(String payload) {
        decide.handle(notification(assessmentReader.readValue(payload)));
    }

    @KafkaListener(
            topics = "${chainnews.validation.messaging.model-review-topic:causal-model-review.completed.v1}",
            groupId = "${chainnews.validation.messaging.consumer-name:chainnews-validation-v1}",
            containerFactory = "validationKafkaListenerContainerFactory")
    /** @deprecated Schema-1 reviews. Schema 2 is applied by {@link #modelReviewCompletedV2}. */
    @Deprecated
    void modelReviewCompleted(String payload) {
        var message = (ModelReviewCompletedMessage) modelReviewReader.readValue(payload);
        if (message.messageId() == null
                || message.schemaVersion() == null
                || message.schemaVersion() != 1
                || message.reviewId() == null
                || message.priorDecisionId() == null
                || message.hypothesisId() == null
                || message.outcome() == null) {
            throw new ValidationContractException("invalid model review envelope");
        }
        if (recordOperationalReview(message)) return;
        if (message.confidence() == null) throw new ValidationContractException("model review confidence is required");
        try {
            var outcome = ApplyModelReview.ModelOutcome.valueOf(message.outcome());
            var type = message.relationType() == null ? null : RelationType.valueOf(message.relationType());
            modelReview.apply(new ApplyModelReview.Input(
                    message.reviewId(),
                    message.priorDecisionId(),
                    message.hypothesisId(),
                    outcome,
                    type,
                    message.confidence(),
                    message.messageId()));
        } catch (IllegalArgumentException invalid) {
            throw new ValidationContractException("invalid model review verdict");
        }
    }

    @KafkaListener(
            topics = "${chainnews.validation.messaging.model-review-v2-topic:causal-model-review.completed.v2}",
            groupId = "${chainnews.validation.messaging.consumer-name:chainnews-validation-v1}",
            containerFactory = "validationKafkaListenerContainerFactory")
    void modelReviewCompletedV2(String payload) {
        if (!finalVerdictV2) return;
        var message = (ModelReviewCompletedMessage) modelReviewReader.readValue(payload);
        if (message.messageId() == null
                || message.schemaVersion() == null
                || message.schemaVersion() != 2
                || message.reviewId() == null
                || message.priorDecisionId() == null
                || message.hypothesisId() == null
                || message.outcome() == null) {
            throw new ValidationContractException("invalid final verdict envelope");
        }
        if (message.direction() == null || message.evidenceLevel() == null || message.contractVersion() == null) {
            modelReview.recordContractFailure(message.reviewId(), message.priorDecisionId(), message.hypothesisId());
            return;
        }
        if (recordOperationalReview(message)) return;
        try {
            modelReview.applyFinalOrRecordContractFailure(new ApplyModelReview.FinalInput(
                    message.reviewId(),
                    message.priorDecisionId(),
                    message.hypothesisId(),
                    ApplyModelReview.ModelOutcome.valueOf(message.outcome()),
                    message.relationType() == null ? null : RelationType.valueOf(message.relationType()),
                    message.direction(),
                    message.evidenceLevel(),
                    message.contractVersion(),
                    Boolean.TRUE.equals(message.evidenceResolved()),
                    Boolean.TRUE.equals(message.pairBound()),
                    message.sourceEventId(),
                    message.targetEventId(),
                    Boolean.TRUE.equals(message.currentSnapshot()),
                    message.materialFingerprint(),
                    message.citedEvidenceIds(),
                    message.directionEvidenceIds(),
                    message.supportingEvidenceIds(),
                    message.counterEvidenceIds(),
                    message.alternativeEvidenceIds(),
                    message.mechanismEvidenceIds(),
                    message.evidenceCatalog() == null
                            ? List.of()
                            : message.evidenceCatalog().stream()
                                    .map(item -> new FinalVerdictActivation.EvidenceProof(
                                            item.evidenceId(),
                                            item.eventId(),
                                            item.mentionId(),
                                            item.articleId(),
                                            item.contentHash(),
                                            item.startOffset(),
                                            item.endOffset(),
                                            item.quoteHash(),
                                            item.claimId(),
                                            item.causeEventId(),
                                            item.effectEventId(),
                                            item.bindingState(),
                                            Boolean.TRUE.equals(item.canonical())))
                                    .toList(),
                    message.messageId()));
        } catch (IllegalArgumentException invalid) {
            modelReview.recordContractFailure(message.reviewId(), message.priorDecisionId(), message.hypothesisId());
        }
    }

    private boolean recordOperationalReview(ModelReviewCompletedMessage message) {
        for (var outcome : ApplyModelReview.OperationalOutcome.values()) {
            if (outcome.name().equals(message.outcome())) {
                modelReview.recordOperational(
                        message.reviewId(), message.priorDecisionId(), message.hypothesisId(), outcome);
                return true;
            }
        }
        return false;
    }

    static AssessmentNotification notification(AssessmentCompletedMessage message) {
        if (message.messageId() == null || message.analysisId() == null || message.schemaVersion() == null) {
            throw new ValidationContractException("invalid assessment envelope");
        }
        if (message.schemaVersion() != 2) {
            // Older contracts are recorded and ignored: they can never create a relation.
            return new AssessmentNotification(
                    message.messageId(),
                    message.schemaVersion(),
                    message.analysisId(),
                    null,
                    message.candidateId(),
                    0,
                    null,
                    null,
                    0,
                    null,
                    null,
                    null,
                    null,
                    message.correlationId(),
                    message.causationId());
        }
        if (message.hypothesisId() == null
                || message.candidateId() == null
                || message.lifecycleVersion() == null
                || message.lifecycleVersion() <= 0
                || message.targetGeneration() == null
                || message.targetGeneration() <= 0
                || message.runId() == null
                || message.sourceEventId() == null
                || message.targetEventId() == null
                || message.sourceEventId().equals(message.targetEventId())
                || !ValidationFingerprint.valid(message.evaluationFingerprint())
                || !ValidationFingerprint.valid(message.inputFingerprint())
                || !Boolean.FALSE.equals(message.trusted())) {
            throw new ValidationContractException("invalid assessment envelope");
        }
        return new AssessmentNotification(
                message.messageId(),
                2,
                message.analysisId(),
                message.hypothesisId(),
                message.candidateId(),
                message.lifecycleVersion(),
                message.evaluationFingerprint(),
                message.runId(),
                message.targetGeneration(),
                message.sourceEventId(),
                message.targetEventId(),
                message.inputFingerprint(),
                message.contextFingerprint(),
                message.correlationId(),
                message.causationId());
    }
}
