package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.application.ValidationContractException;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.ReasonCode;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FinalVerdictActivationTest {
    private static final UUID SOURCE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID TARGET = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Test
    void reportedAcceptActivatesWithoutACue() {
        var result = FinalVerdictActivation.decide(verdict("LLM_ACCEPT", "FORWARD", "REPORTED", true, true));
        assertEquals(DecisionOutcome.ACCEPT, result.outcome());
        assertEquals(ReasonCode.LLM_ACCEPTED, result.reasons().getFirst());
        assertEquals("REPORTED", result.evidenceLevel());
    }

    @Test
    void hypothesizedDoesNotActivate() {
        var result = FinalVerdictActivation.decide(verdict("LLM_ACCEPT", "FORWARD", "HYPOTHESIZED", true, true));
        assertEquals(DecisionOutcome.DEFER, result.outcome());
        assertEquals(ReasonCode.FINAL_VERDICT_HYPOTHESIZED, result.reasons().getFirst());
    }

    @Test
    void reverseCommonCauseAndUnresolvedDoNotActivate() {
        for (var direction : new String[] {"REVERSE", "COMMON_CAUSE", "UNRESOLVED"}) {
            var result = FinalVerdictActivation.decide(verdict("LLM_ACCEPT", direction, "SUPPORTED", true, true));
            assertEquals(DecisionOutcome.DEFER, result.outcome());
            assertEquals(ReasonCode.FINAL_VERDICT_DIRECTION, result.reasons().getFirst());
        }
    }

    @Test
    void unresolvedOrWrongBoundEvidenceDoesNotActivate() {
        assertThrows(
                ValidationContractException.class,
                () -> FinalVerdictActivation.decide(verdict("LLM_ACCEPT", "FORWARD", "REPORTED", false, true)));
        assertThrows(
                ValidationContractException.class,
                () -> FinalVerdictActivation.decide(verdict("LLM_ACCEPT", "FORWARD", "REPORTED", true, false)));
    }

    @Test
    void unresolvedMechanismIsPersistableAsDeferWithoutPretendingEvidenceWasResolved() {
        var result =
                FinalVerdictActivation.decide(verdict("LLM_UNRESOLVED", "UNRESOLVED", "HYPOTHESIZED", false, true));

        assertEquals(DecisionOutcome.DEFER, result.outcome());
        assertEquals(ReasonCode.LLM_UNRESOLVED, result.reasons().getFirst());
    }

    @Test
    void ungroundedRejectIsDowngradedToDeferButAnUngroundedAcceptIsAContractFailure() {
        assertEquals(
                DecisionOutcome.DEFER,
                FinalVerdictActivation.decide(verdict("LLM_REJECT", "UNRESOLVED", "HYPOTHESIZED", false, true))
                        .outcome());
        assertThrows(
                ValidationContractException.class,
                () -> FinalVerdictActivation.decide(verdict("LLM_ACCEPT", "FORWARD", "REPORTED", false, true)));
    }

    @Test
    void sourceAfterTargetIsNotAnInput() {
        var result = FinalVerdictActivation.decide(verdict("LLM_ACCEPT", "FORWARD", "REPORTED", true, true));
        assertEquals(DecisionOutcome.ACCEPT, result.outcome());
    }

    @Test
    void operationalOutcomesDeferInsteadOfRejectingSemantically() {
        for (var outcome : new String[] {"TECHNICAL_BLOCKED", "PENDING_BUDGET", "DEFERRED_NO_GROUNDED_CONTEXT"}) {
            assertEquals(
                    DecisionOutcome.DEFER,
                    FinalVerdictActivation.decide(verdict(outcome, "FORWARD", "HYPOTHESIZED", true, true))
                            .outcome());
        }
    }

    @Test
    void staleIncompleteAndForeignEvidenceCannotActivate() {
        var proof = new FinalVerdictActivation.EvidenceProof(
                "e1",
                SOURCE,
                UUID.randomUUID(),
                UUID.randomUUID(),
                "a".repeat(64),
                10,
                20,
                "b".repeat(64),
                null,
                null,
                null,
                null,
                true);
        var base = new FinalVerdictActivation.Verdict(
                2,
                "LLM_ACCEPT",
                "FORWARD",
                "REPORTED",
                "INFLUENCE",
                SOURCE,
                TARGET,
                true,
                true,
                true,
                "c".repeat(64),
                List.of("e1"),
                List.of(),
                List.of(proof));
        assertEquals(DecisionOutcome.ACCEPT, FinalVerdictActivation.decide(base).outcome());
        assertThrows(
                ValidationContractException.class,
                () -> FinalVerdictActivation.decide(new FinalVerdictActivation.Verdict(
                        2,
                        base.outcome(),
                        base.direction(),
                        base.evidenceLevel(),
                        base.relationType(),
                        SOURCE,
                        TARGET,
                        true,
                        true,
                        false,
                        base.materialFingerprint(),
                        base.citedEvidenceIds(),
                        base.directionEvidenceIds(),
                        base.evidenceCatalog())));
        assertThrows(
                ValidationContractException.class,
                () -> FinalVerdictActivation.decide(new FinalVerdictActivation.Verdict(
                        2,
                        base.outcome(),
                        base.direction(),
                        base.evidenceLevel(),
                        base.relationType(),
                        SOURCE,
                        TARGET,
                        true,
                        true,
                        true,
                        base.materialFingerprint(),
                        base.citedEvidenceIds(),
                        base.directionEvidenceIds(),
                        List.of())));
        var foreign = new FinalVerdictActivation.EvidenceProof(
                "e1",
                UUID.randomUUID(),
                proof.mentionId(),
                proof.articleId(),
                proof.contentHash(),
                proof.startOffset(),
                proof.endOffset(),
                proof.quoteHash(),
                null,
                null,
                null,
                null,
                true);
        assertThrows(
                ValidationContractException.class,
                () -> FinalVerdictActivation.decide(new FinalVerdictActivation.Verdict(
                        2,
                        base.outcome(),
                        base.direction(),
                        base.evidenceLevel(),
                        base.relationType(),
                        SOURCE,
                        TARGET,
                        true,
                        true,
                        true,
                        base.materialFingerprint(),
                        List.of("e1"),
                        List.of(),
                        List.of(foreign))));
    }

    @Test
    void anAllowListedForeignPendingClaimMayBeAnAlternativeButNotSupportingEvidence() {
        var alternativeEvent = UUID.randomUUID();
        var supporting = new FinalVerdictActivation.EvidenceProof(
                "support",
                SOURCE,
                UUID.randomUUID(),
                UUID.randomUUID(),
                "a".repeat(64),
                1,
                10,
                "b".repeat(64),
                null,
                null,
                null,
                null,
                true);
        var alternative = new FinalVerdictActivation.EvidenceProof(
                "alternative",
                alternativeEvent,
                UUID.randomUUID(),
                UUID.randomUUID(),
                "c".repeat(64),
                2,
                20,
                "d".repeat(64),
                UUID.randomUUID(),
                alternativeEvent,
                TARGET,
                "PENDING_CAUSE_BINDING",
                false);
        var accepted = new FinalVerdictActivation.Verdict(
                2,
                "LLM_ACCEPT",
                "FORWARD",
                "SUPPORTED",
                "INFLUENCE",
                SOURCE,
                TARGET,
                true,
                true,
                true,
                "e".repeat(64),
                List.of("support", "alternative"),
                List.of(),
                List.of("support"),
                List.of(),
                List.of("alternative"),
                List.of(supporting, alternative));

        assertEquals(
                DecisionOutcome.ACCEPT, FinalVerdictActivation.decide(accepted).outcome());

        var foreignAsSupport = new FinalVerdictActivation.Verdict(
                2,
                accepted.outcome(),
                accepted.direction(),
                accepted.evidenceLevel(),
                accepted.relationType(),
                SOURCE,
                TARGET,
                true,
                true,
                true,
                accepted.materialFingerprint(),
                accepted.citedEvidenceIds(),
                List.of(),
                List.of("support", "alternative"),
                List.of(),
                List.of(),
                accepted.evidenceCatalog());
        assertThrows(ValidationContractException.class, () -> FinalVerdictActivation.decide(foreignAsSupport));
    }

    @Test
    void retrievedIntermediateEvidenceMaySupportOnlyAnExplicitMechanismStep() {
        var intermediate = UUID.randomUUID();
        var proof = new FinalVerdictActivation.EvidenceProof(
                "mechanism",
                intermediate,
                UUID.randomUUID(),
                UUID.randomUUID(),
                "a".repeat(64),
                2,
                20,
                "b".repeat(64),
                UUID.randomUUID(),
                SOURCE,
                intermediate,
                "BOUND",
                true);
        var verdict = new FinalVerdictActivation.Verdict(
                2,
                "LLM_ACCEPT",
                "FORWARD",
                "SUPPORTED",
                "INFLUENCE",
                SOURCE,
                TARGET,
                true,
                true,
                true,
                "c".repeat(64),
                List.of("mechanism"),
                List.of(),
                List.of("mechanism"),
                List.of(),
                List.of(),
                List.of("mechanism"),
                List.of(proof));

        assertEquals(
                DecisionOutcome.ACCEPT, FinalVerdictActivation.decide(verdict).outcome());

        var unboundRole = new FinalVerdictActivation.Verdict(
                2,
                verdict.outcome(),
                verdict.direction(),
                verdict.evidenceLevel(),
                verdict.relationType(),
                SOURCE,
                TARGET,
                true,
                true,
                true,
                verdict.materialFingerprint(),
                verdict.citedEvidenceIds(),
                verdict.directionEvidenceIds(),
                verdict.supportingEvidenceIds(),
                verdict.counterEvidenceIds(),
                verdict.alternativeEvidenceIds(),
                List.of(proof));
        assertThrows(ValidationContractException.class, () -> FinalVerdictActivation.decide(unboundRole));
    }

    private static FinalVerdictActivation.Verdict verdict(
            String outcome, String direction, String level, boolean resolved, boolean bound) {
        var relationType = "LLM_ACCEPT".equals(outcome) ? "INFLUENCE" : null;
        var quote = "The source event contributed to the target event.";
        var proof = new FinalVerdictActivation.EvidenceProof(
                "E1",
                SOURCE,
                UUID.randomUUID(),
                UUID.randomUUID(),
                ValidationFingerprint.sha256(quote),
                0,
                quote.length(),
                ValidationFingerprint.sha256(quote),
                null,
                null,
                null,
                null,
                true);
        return new FinalVerdictActivation.Verdict(
                2,
                outcome,
                direction,
                level,
                relationType,
                SOURCE,
                TARGET,
                resolved,
                bound,
                true,
                ValidationFingerprint.sha256("dossier:" + SOURCE + ":" + TARGET),
                List.of(proof.evidenceId()),
                List.of(),
                List.of(proof));
    }
}
