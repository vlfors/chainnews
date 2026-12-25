package dev.vlfors.chainnews.validation.internal.adapter.messaging;

import dev.vlfors.chainnews.validation.internal.application.ValidationContractException;
import dev.vlfors.chainnews.validation.internal.application.decision.ApplyModelReview;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class ValidationConsumerTest {
    @Test
    void validV2EnvelopeBecomesANotification() {
        var message = message(2, UUID.randomUUID(), false);
        var notification = ValidationConsumer.notification(message);

        assertThat(notification.hypothesisId()).isEqualTo(message.hypothesisId());
        assertThat(notification.targetGeneration()).isEqualTo(3);
    }

    @Test
    void olderContractIsRecognisedButCarriesNoHypothesis() {
        var notification = ValidationConsumer.notification(message(1, null, false));

        assertThat(notification.schemaVersion()).isEqualTo(1);
        assertThat(notification.hypothesisId()).isNull();
    }

    @Test
    void malformedOrTrustedEnvelopesArePermanentErrors() {
        assertThatThrownBy(() -> ValidationConsumer.notification(message(2, null, false)))
                .isInstanceOf(ValidationContractException.class);
        assertThatThrownBy(() -> ValidationConsumer.notification(message(2, UUID.randomUUID(), true)))
                .isInstanceOf(ValidationContractException.class);
    }

    @Test
    void technicalBlockWithoutConfidenceIsConsumedAsOperationalAuditOnly() {
        var apply = mock(ApplyModelReview.class);
        var consumer = new ValidationConsumer(null, null, apply, new ObjectMapper());

        assertThatCode(() -> consumer.modelReviewCompleted(modelReview("TECHNICAL_BLOCKED", null, null)))
                .as("technical block must not be a permanent error, otherwise it lands in the DLT")
                .doesNotThrowAnyException();
        verify(apply)
                .recordOperational(
                        ArgumentMatchers.any(),
                        ArgumentMatchers.any(),
                        ArgumentMatchers.any(),
                        ArgumentMatchers.eq(ApplyModelReview.OperationalOutcome.TECHNICAL_BLOCKED));
    }

    @Test
    void semanticVerdictWithoutConfidenceIsAPermanentContractError() {
        var apply = mock(ApplyModelReview.class);
        var consumer = new ValidationConsumer(null, null, apply, new ObjectMapper());

        assertThatThrownBy(() -> consumer.modelReviewCompleted(modelReview("LLM_ACCEPT", "CONTRIBUTES_TO", null)))
                .isInstanceOf(ValidationContractException.class);
        assertThatThrownBy(() -> consumer.modelReviewCompleted(modelReview("NOT_A_VERDICT", null, 0.5)))
                .isInstanceOf(ValidationContractException.class);
        verifyNoInteractions(apply);
    }

    @Test
    void terminalV2ReviewWithMissingVerdictFieldsIsAuditedInsteadOfLeftRunnable() {
        var apply = mock(ApplyModelReview.class);
        var consumer = new ValidationConsumer(null, null, apply, new ObjectMapper(), true);
        var reviewId = UUID.randomUUID();
        var priorDecisionId = UUID.randomUUID();
        var hypothesisId = UUID.randomUUID();
        var payload = """
                {"messageId":"%s","schemaVersion":2,"reviewId":"%s","priorDecisionId":"%s",
                 "hypothesisId":"%s","outcome":"LLM_UNRESOLVED"}
                """.formatted(UUID.randomUUID(), reviewId, priorDecisionId, hypothesisId);

        assertThatCode(() -> consumer.modelReviewCompletedV2(payload)).doesNotThrowAnyException();
        verify(apply).recordContractFailure(reviewId, priorDecisionId, hypothesisId);
    }

    @Test
    void v2OperationalOutcomeUsesTheSameTypedAudit() {
        var apply = mock(ApplyModelReview.class);
        var consumer = new ValidationConsumer(null, null, apply, new ObjectMapper(), true);
        var reviewId = UUID.randomUUID();
        var priorDecisionId = UUID.randomUUID();
        var hypothesisId = UUID.randomUUID();
        var payload = """
                {"messageId":"%s","schemaVersion":2,"reviewId":"%s","priorDecisionId":"%s",
                 "hypothesisId":"%s","outcome":"PENDING_BUDGET","direction":"UNRESOLVED",
                 "evidenceLevel":"HYPOTHESIZED","contractVersion":2}
                """.formatted(UUID.randomUUID(), reviewId, priorDecisionId, hypothesisId);

        consumer.modelReviewCompletedV2(payload);

        verify(apply)
                .recordOperational(
                        reviewId, priorDecisionId, hypothesisId, ApplyModelReview.OperationalOutcome.PENDING_BUDGET);
    }

    /** Same shape as the causality outbox payload, including fields validation ignores. */
    private static String modelReview(String outcome, String relationType, Double confidence) {
        return """
                {"messageId":"%s","schemaVersion":1,"reviewId":"%s","priorDecisionId":"%s","hypothesisId":"%s",
                 "candidateId":"%s","sourceEventId":"%s","targetEventId":"%s","tier":"TERRA","model":"terra",
                 "reviewCount":2,"outcome":"%s","relationType":%s,"confidence":%s,
                 "hardBlockCodes":["ADJUDICATOR_CAUSALITYCONTRACTEXCEPTION"]}
                """.formatted(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        outcome,
                        relationType == null ? "null" : "\"" + relationType + "\"",
                        confidence);
    }

    private static AssessmentCompletedMessage message(int schemaVersion, UUID hypothesisId, boolean trusted) {
        return new AssessmentCompletedMessage(
                UUID.randomUUID(),
                schemaVersion,
                UUID.randomUUID(),
                hypothesisId,
                UUID.randomUUID(),
                1L,
                ValidationFingerprint.sha256("e"),
                UUID.randomUUID(),
                3L,
                UUID.randomUUID(),
                UUID.randomUUID(),
                ValidationFingerprint.sha256("i"),
                ValidationFingerprint.sha256("c"),
                trusted,
                UUID.randomUUID(),
                UUID.randomUUID());
    }
}
