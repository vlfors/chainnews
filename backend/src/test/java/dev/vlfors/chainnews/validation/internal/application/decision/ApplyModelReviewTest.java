package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.application.port.ModelReviewApplicationAudit;
import dev.vlfors.chainnews.validation.internal.application.port.RelationDecisionPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationClock;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTransactions;
import dev.vlfors.chainnews.validation.internal.domain.CandidateDiscovery;
import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.CheckResult;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.DecisionSupportProfile;
import dev.vlfors.chainnews.validation.internal.domain.EventRelation;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisIdentity;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisReconciliation;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisStatus;
import dev.vlfors.chainnews.validation.internal.domain.ReasonCode;
import dev.vlfors.chainnews.validation.internal.domain.RelationHypothesis;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;
import dev.vlfors.chainnews.validation.internal.domain.RelationType;
import dev.vlfors.chainnews.validation.internal.domain.SchedulingState;
import dev.vlfors.chainnews.validation.internal.domain.SemanticState;
import dev.vlfors.chainnews.validation.internal.domain.TemporalOutcome;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import dev.vlfors.chainnews.validation.internal.domain.VerificationReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

class ApplyModelReviewTest {
    @Test
    void shadowModeRecordsLlmDecisionAndReviewWithoutCreatingRelation() {
        var identity = HypothesisIdentity.influence(UUID.randomUUID(), UUID.randomUUID());
        var prior = prior(identity.hypothesisId());
        var hypothesis = new RelationHypothesis(
                prior.hypothesisId(),
                identity,
                HypothesisStatus.DEFERRED,
                1,
                prior.decisionId(),
                1,
                1,
                Instant.EPOCH,
                Instant.EPOCH);
        var store = new StaleStore(prior, hypothesis);
        var reviewId = UUID.randomUUID();
        var apply = new ApplyModelReview(
                store, new NoopPublisher(), transactional(), Instant::now, true, new RecordingAudit());

        assertThat(apply.apply(new ApplyModelReview.Input(
                        reviewId,
                        prior.decisionId(),
                        prior.hypothesisId(),
                        ApplyModelReview.ModelOutcome.LLM_ACCEPT,
                        RelationType.CONTRIBUTES_TO,
                        0.8,
                        UUID.randomUUID())))
                .isTrue();

        assertThat(store.committedDecision.reviewId()).isEqualTo(reviewId);
        assertThat(store.committedDecision.authority()).isEqualTo(CausalDecision.Authority.LLM);
        assertThat(store.transition.change()).isEqualTo(RelationLifecycle.Change.NONE);
        assertThat(store.transition.version()).isNull();
    }

    @Test
    void shadowFinalVerdictRecordsTheStatedLevelWithoutCreatingRelation() {
        var identity = HypothesisIdentity.influence(UUID.randomUUID(), UUID.randomUUID());
        var prior = prior(identity.hypothesisId(), plausibleOnlyFacts());
        var hypothesis = new RelationHypothesis(
                prior.hypothesisId(),
                identity,
                HypothesisStatus.DEFERRED,
                1,
                prior.decisionId(),
                1,
                1,
                Instant.EPOCH,
                Instant.EPOCH);
        var store = new StaleStore(prior, hypothesis);
        var apply = new ApplyModelReview(
                store, new NoopPublisher(), transactional(), Instant::now, true, new RecordingAudit());

        assertThat(apply.applyFinal(finalInput(prior, identity, true))).isTrue();

        assertThat(store.committedDecision.outcome()).isEqualTo(DecisionOutcome.ACCEPT);
        assertThat(store.committedDecision.decisionPolicyVersion()).isEqualTo(FinalVerdictActivation.VERSION);
        assertThat(store.statedEvidenceLevel).isEqualTo("REPORTED");
        assertThat(store.transition.change()).isEqualTo(RelationLifecycle.Change.NONE);
        assertThat(store.transition.version()).isNull();
    }

    @Test
    void finalVerdictOutsideShadowCreatesTheRelationFromTheVerdictItself() {
        var identity = HypothesisIdentity.influence(UUID.randomUUID(), UUID.randomUUID());
        var prior = prior(identity.hypothesisId(), plausibleOnlyFacts());
        var hypothesis = new RelationHypothesis(
                prior.hypothesisId(),
                identity,
                HypothesisStatus.DEFERRED,
                1,
                prior.decisionId(),
                1,
                1,
                Instant.EPOCH,
                Instant.EPOCH);
        var store = new StaleStore(prior, hypothesis);
        var apply = new ApplyModelReview(
                store, new NoopPublisher(), transactional(), Instant::now, false, new RecordingAudit());

        assertThat(apply.applyFinal(finalInput(prior, identity, true))).isTrue();

        assertThat(store.transition.change()).isEqualTo(RelationLifecycle.Change.ACCEPTED);
        assertThat(store.transition.version()).isNotNull();
        assertThat(store.statedEvidenceLevel).isEqualTo("REPORTED");
    }

    @Test
    void finalAcceptThatWouldCloseAGraphCycleIsStoredAsDeferredWithoutARelation() {
        var identity = HypothesisIdentity.influence(UUID.randomUUID(), UUID.randomUUID());
        var prior = prior(identity.hypothesisId(), plausibleOnlyFacts());
        var hypothesis = new RelationHypothesis(
                prior.hypothesisId(),
                identity,
                HypothesisStatus.DEFERRED,
                1,
                prior.decisionId(),
                1,
                1,
                Instant.EPOCH,
                Instant.EPOCH);
        var store = new StaleStore(prior, hypothesis);
        store.cycle = true;
        var apply = new ApplyModelReview(
                store, new NoopPublisher(), transactional(), Instant::now, false, new RecordingAudit());

        assertThat(apply.applyFinal(finalInput(prior, identity, true))).isTrue();

        assertThat(store.committedDecision.outcome()).isEqualTo(DecisionOutcome.DEFER);
        assertThat(store.committedDecision.reasonCodes()).containsExactly(ReasonCode.GRAPH_CYCLE_DETECTED);
        assertThat(store.transition.change()).isEqualTo(RelationLifecycle.Change.NONE);
    }

    @Test
    void shadowFinalAcceptForAnUnresolvedClassificationKeepsItsSemanticVerdictWithoutCreatingARelation() {
        var identity = HypothesisIdentity.influence(UUID.randomUUID(), UUID.randomUUID());
        var unresolved = new VerificationReport.Facts(
                true,
                false,
                "SUPPORTED",
                RelationType.CONTRIBUTES_TO,
                List.of("UNRESOLVED_CLASSIFICATION"),
                List.of(),
                List.of(),
                "OK",
                List.of(VerificationReport.StepSupport.SUPPORTED),
                List.of(),
                false);
        var prior = prior(identity.hypothesisId(), unresolved);
        var hypothesis = new RelationHypothesis(
                prior.hypothesisId(),
                identity,
                HypothesisStatus.DEFERRED,
                1,
                prior.decisionId(),
                1,
                1,
                Instant.EPOCH,
                Instant.EPOCH);
        var store = new StaleStore(prior, hypothesis);
        var apply = new ApplyModelReview(
                store, new NoopPublisher(), transactional(), Instant::now, true, new RecordingAudit());

        assertThat(apply.applyFinal(finalInput(prior, identity, true))).isTrue();

        assertThat(store.committedDecision.outcome()).isEqualTo(DecisionOutcome.ACCEPT);
        assertThat(store.committedDecision.acceptedRelationType()).isEqualTo(RelationType.CONTRIBUTES_TO);
        assertThat(store.committedDecision.reasonCodes()).containsExactly(ReasonCode.LLM_ACCEPTED);
        assertThat(store.transition.change()).isEqualTo(RelationLifecycle.Change.NONE);
        assertThat(store.transition.version()).isNull();
    }

    @Test
    void newerMaterialGenerationFencesDelayedFinalVerdict() {
        var identity = HypothesisIdentity.influence(UUID.randomUUID(), UUID.randomUUID());
        var prior = prior(identity.hypothesisId(), plausibleOnlyFacts());
        var hypothesis = new RelationHypothesis(
                prior.hypothesisId(),
                identity,
                HypothesisStatus.DEFERRED,
                2,
                prior.decisionId(),
                1,
                1,
                2,
                Instant.EPOCH,
                Instant.EPOCH);
        var store = new StaleStore(prior, hypothesis);
        var audit = new RecordingAudit();
        var apply = new ApplyModelReview(store, new NoopPublisher(), transactional(), Instant::now, false, audit);

        assertThat(apply.applyFinal(finalInput(prior, identity, true))).isFalse();
        assertThat(store.committed).isFalse();
        assertThat(audit.outcome).isEqualTo(ModelReviewApplicationAudit.Outcome.STALE);
    }

    @ParameterizedTest
    @CsvSource({
        "TECHNICAL_BLOCKED, TECHNICAL_BLOCKED, FAILED",
        "PENDING_BUDGET, PENDING, BUDGET_BLOCKED",
        "STALE, PENDING, SUPERSEDED",
        "SUPERSEDED, PENDING, SUPERSEDED"
    })
    void operationalOutcomeIsAuditedWithoutCreatingDecision(
            ApplyModelReview.OperationalOutcome outcome, SemanticState semanticState, SchedulingState schedulingState) {
        var identity = HypothesisIdentity.influence(UUID.randomUUID(), UUID.randomUUID());
        var prior = prior(identity.hypothesisId(), plausibleOnlyFacts());
        var hypothesis = new RelationHypothesis(
                prior.hypothesisId(),
                identity,
                HypothesisStatus.DEFERRED,
                1,
                prior.decisionId(),
                1,
                1,
                Instant.EPOCH,
                Instant.EPOCH);
        var store = new StaleStore(prior, hypothesis);
        var audit = new RecordingAudit();
        var apply = new ApplyModelReview(store, new NoopPublisher(), transactional(), Instant::now, true, audit);

        assertThat(apply.recordOperational(UUID.randomUUID(), prior.decisionId(), prior.hypothesisId(), outcome))
                .isTrue();
        assertThat(store.committed).isFalse();
        assertThat(audit.outcome).isEqualTo(ModelReviewApplicationAudit.Outcome.OPERATIONAL);
        assertThat(audit.semanticState).isEqualTo(semanticState);
        assertThat(audit.schedulingState).isEqualTo(schedulingState);
        assertThat(audit.reasonCode).isEqualTo(outcome.name());
    }

    @Test
    void invalidFinalAcceptIsRecordedAsTechnicalFailureWithoutCreatingDecision() {
        var identity = HypothesisIdentity.influence(UUID.randomUUID(), UUID.randomUUID());
        var prior = prior(identity.hypothesisId(), plausibleOnlyFacts());
        var hypothesis = new RelationHypothesis(
                prior.hypothesisId(),
                identity,
                HypothesisStatus.DEFERRED,
                1,
                prior.decisionId(),
                1,
                1,
                Instant.EPOCH,
                Instant.EPOCH);
        var store = new StaleStore(prior, hypothesis);
        var audit = new RecordingAudit();
        var apply = new ApplyModelReview(store, new NoopPublisher(), transactional(), Instant::now, true, audit);
        var invalid = finalInput(prior, identity, false);

        assertThat(apply.applyFinalOrRecordContractFailure(invalid)).isTrue();
        assertThat(store.committed).isFalse();
        assertThat(audit.outcome).isEqualTo(ModelReviewApplicationAudit.Outcome.OPERATIONAL);
        assertThat(audit.semanticState).isEqualTo(SemanticState.TECHNICAL_BLOCKED);
        assertThat(audit.schedulingState).isEqualTo(SchedulingState.FAILED);
        assertThat(audit.reasonCode).isEqualTo("FINAL_VERDICT_CONTRACT_INVALID");
    }

    @Test
    void finalAcceptWithoutPairAndCatalogIsAuditedWithoutCreatingDecision() {
        var identity = HypothesisIdentity.influence(UUID.randomUUID(), UUID.randomUUID());
        var prior = prior(identity.hypothesisId(), plausibleOnlyFacts());
        var hypothesis = new RelationHypothesis(
                prior.hypothesisId(),
                identity,
                HypothesisStatus.DEFERRED,
                1,
                prior.decisionId(),
                1,
                1,
                Instant.EPOCH,
                Instant.EPOCH);
        var store = new StaleStore(prior, hypothesis);
        var audit = new RecordingAudit();
        var apply = new ApplyModelReview(store, new NoopPublisher(), transactional(), Instant::now, false, audit);
        var invalid = new ApplyModelReview.FinalInput(
                UUID.randomUUID(),
                prior.decisionId(),
                prior.hypothesisId(),
                ApplyModelReview.ModelOutcome.LLM_ACCEPT,
                RelationType.CONTRIBUTES_TO,
                "FORWARD",
                "REPORTED",
                2,
                true,
                true,
                null,
                null,
                true,
                "0".repeat(64),
                List.of("legacy"),
                List.of(),
                List.of("legacy"),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                UUID.randomUUID());

        assertThat(apply.applyFinalOrRecordContractFailure(invalid)).isTrue();

        assertThat(store.committed).isFalse();
        assertThat(audit.outcome).isEqualTo(ModelReviewApplicationAudit.Outcome.OPERATIONAL);
    }

    private static ApplyModelReview.FinalInput finalInput(
            CausalDecision prior, HypothesisIdentity identity, boolean evidenceResolved) {
        var quote = "The source event contributed to the target event.";
        var proof = new FinalVerdictActivation.EvidenceProof(
                "E1",
                identity.sourceEventId(),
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
        return new ApplyModelReview.FinalInput(
                UUID.randomUUID(),
                prior.decisionId(),
                prior.hypothesisId(),
                ApplyModelReview.ModelOutcome.LLM_ACCEPT,
                RelationType.CONTRIBUTES_TO,
                "FORWARD",
                "REPORTED",
                2,
                evidenceResolved,
                true,
                identity.sourceEventId(),
                identity.targetEventId(),
                true,
                ValidationFingerprint.sha256("dossier:" + identity.hypothesisId()),
                List.of(proof.evidenceId()),
                List.of(),
                List.of(proof.evidenceId()),
                List.of(),
                List.of(),
                List.of(),
                List.of(proof),
                UUID.randomUUID());
    }

    @Test
    void authoritativeAcceptCreatesExactlyOneVersionedRelation() {
        var identity = HypothesisIdentity.influence(UUID.randomUUID(), UUID.randomUUID());
        var prior = prior(identity.hypothesisId());
        var hypothesis = new RelationHypothesis(
                prior.hypothesisId(),
                identity,
                HypothesisStatus.DEFERRED,
                1,
                prior.decisionId(),
                1,
                1,
                Instant.EPOCH,
                Instant.EPOCH);
        var store = new StaleStore(prior, hypothesis);
        var apply = new ApplyModelReview(
                store, new NoopPublisher(), transactional(), Instant::now, false, new RecordingAudit());

        assertThat(apply.apply(new ApplyModelReview.Input(
                        UUID.randomUUID(),
                        prior.decisionId(),
                        prior.hypothesisId(),
                        ApplyModelReview.ModelOutcome.LLM_ACCEPT,
                        RelationType.CONTRIBUTES_TO,
                        0.8,
                        UUID.randomUUID())))
                .isTrue();

        assertThat(store.transition.change()).isEqualTo(RelationLifecycle.Change.ACCEPTED);
        assertThat(store.transition.version()).isNotNull().satisfies(relation -> {
            assertThat(relation.hypothesisId()).isEqualTo(prior.hypothesisId());
            assertThat(relation.relationType()).isEqualTo(RelationType.CONTRIBUTES_TO);
        });
    }

    /** REL-56: Terra found a plausible channel, but there is no claim and no grounded mechanism. */
    @Test
    void modelAcceptWithoutClaimOrGroundedMechanismStaysDeferred() {
        var identity = HypothesisIdentity.influence(UUID.randomUUID(), UUID.randomUUID());
        var prior = prior(identity.hypothesisId(), plausibleOnlyFacts());
        var hypothesis = new RelationHypothesis(
                prior.hypothesisId(),
                identity,
                HypothesisStatus.DEFERRED,
                1,
                prior.decisionId(),
                1,
                1,
                Instant.EPOCH,
                Instant.EPOCH);
        var store = new StaleStore(prior, hypothesis);
        var apply = new ApplyModelReview(
                store, new NoopPublisher(), transactional(), Instant::now, false, new RecordingAudit());

        assertThat(apply.apply(new ApplyModelReview.Input(
                        UUID.randomUUID(),
                        prior.decisionId(),
                        prior.hypothesisId(),
                        ApplyModelReview.ModelOutcome.LLM_ACCEPT,
                        RelationType.CONTRIBUTES_TO,
                        0.8,
                        UUID.randomUUID())))
                .isTrue();

        assertThat(store.committedDecision.outcome()).isEqualTo(DecisionOutcome.DEFER);
        assertThat(store.committedDecision.acceptedRelationType()).isNull();
        assertThat(store.committedDecision.reasonCodes()).containsExactly(ReasonCode.LLM_ACCEPT_UNGROUNDED);
        assertThat(store.committedDecision.decisionPolicyVersion()).isEqualTo("llm-adjudication-v5");
        assertThat(store.transition.change()).isEqualTo(RelationLifecycle.Change.NONE);
    }

    /** REL-55: even with an explicit claim, a late source for an aggregate target stays deferred. */
    @Test
    void modelAcceptOfALateSourceForAnAggregateTargetStaysDeferred() {
        var identity = HypothesisIdentity.influence(UUID.randomUUID(), UUID.randomUUID());
        var grounded = prior(identity.hypothesisId());
        var report = grounded.verificationReport();
        var late = new VerificationReport(
                report.hypothesisId(),
                report.analysisId(),
                report.verificationPolicyVersion(),
                report.temporalOutcome(),
                CheckResult.of(
                        List.of(),
                        List.of(ReasonCode.TEMPORAL_INDETERMINATE, ReasonCode.LATE_SOURCE_FOR_AGGREGATE_TARGET),
                        List.of()),
                report.evidence(),
                report.mechanism(),
                report.alternatives(),
                report.consistency(),
                report.evidenceRefs(),
                report.facts());
        var prior = new CausalDecision(
                grounded.decisionId(),
                1,
                grounded.hypothesisId(),
                grounded.analysisId(),
                grounded.candidateId(),
                1,
                DecisionOutcome.DEFER,
                null,
                null,
                CausalDecision.Authority.POLICY,
                late,
                grounded.supportProfile(),
                List.of(ReasonCode.LATE_SOURCE_FOR_AGGREGATE_TARGET),
                "verification-v1",
                "scoring-v1",
                "policy-v1",
                ValidationFingerprint.sha256("input"),
                Instant.EPOCH);
        var hypothesis = new RelationHypothesis(
                prior.hypothesisId(),
                identity,
                HypothesisStatus.DEFERRED,
                1,
                prior.decisionId(),
                1,
                1,
                Instant.EPOCH,
                Instant.EPOCH);
        var store = new StaleStore(prior, hypothesis);
        var apply = new ApplyModelReview(
                store, new NoopPublisher(), transactional(), Instant::now, false, new RecordingAudit());

        assertThat(apply.apply(new ApplyModelReview.Input(
                        UUID.randomUUID(),
                        prior.decisionId(),
                        prior.hypothesisId(),
                        ApplyModelReview.ModelOutcome.LLM_ACCEPT,
                        RelationType.CONTRIBUTES_TO,
                        0.8,
                        UUID.randomUUID())))
                .isTrue();
        assertThat(store.committedDecision.outcome()).isEqualTo(DecisionOutcome.DEFER);
        assertThat(store.committedDecision.reasonCodes()).containsExactly(ReasonCode.LATE_SOURCE_FOR_AGGREGATE_TARGET);
    }

    /** REL-53: grounded, but the dates do not order the events and no claim states the order. */
    @Test
    void modelAcceptWithoutAnEstablishedDirectionStaysDeferred() {
        var identity = HypothesisIdentity.influence(UUID.randomUUID(), UUID.randomUUID());
        var prior = prior(identity.hypothesisId(), groundedFacts(), TemporalOutcome.TEMPORAL_INDETERMINATE);
        var hypothesis = new RelationHypothesis(
                prior.hypothesisId(),
                identity,
                HypothesisStatus.DEFERRED,
                1,
                prior.decisionId(),
                1,
                1,
                Instant.EPOCH,
                Instant.EPOCH);
        var store = new StaleStore(prior, hypothesis);
        var apply = new ApplyModelReview(
                store, new NoopPublisher(), transactional(), Instant::now, false, new RecordingAudit());

        assertThat(apply.apply(new ApplyModelReview.Input(
                        UUID.randomUUID(),
                        prior.decisionId(),
                        prior.hypothesisId(),
                        ApplyModelReview.ModelOutcome.LLM_ACCEPT,
                        RelationType.CONTRIBUTES_TO,
                        0.8,
                        UUID.randomUUID())))
                .isTrue();
        assertThat(store.committedDecision.outcome()).isEqualTo(DecisionOutcome.DEFER);
        assertThat(store.committedDecision.reasonCodes()).containsExactly(ReasonCode.DIRECTION_UNCERTAIN);
    }

    @Test
    void ignoresLateReviewWhenAnotherDecisionIsAlreadyCurrent() {
        var prior = prior();
        var identity = HypothesisIdentity.influence(UUID.randomUUID(), UUID.randomUUID());
        var hypothesis = new RelationHypothesis(
                identity.hypothesisId(),
                identity,
                HypothesisStatus.ACTIVE,
                2,
                UUID.randomUUID(),
                2,
                1,
                Instant.EPOCH,
                Instant.EPOCH);
        var store = new StaleStore(prior, hypothesis);
        var audit = new RecordingAudit();
        var apply = new ApplyModelReview(store, new NoopPublisher(), transactional(), Instant::now, true, audit);

        var applied = apply.apply(new ApplyModelReview.Input(
                UUID.randomUUID(),
                prior.decisionId(),
                prior.hypothesisId(),
                ApplyModelReview.ModelOutcome.LLM_REJECT,
                null,
                0.4,
                UUID.randomUUID()));

        assertThat(applied).isFalse();
        assertThat(store.committed).isFalse();
        assertThat(audit.outcome).isEqualTo(ModelReviewApplicationAudit.Outcome.STALE);
    }

    private static CausalDecision prior() {
        return prior(UUID.randomUUID());
    }

    private static CausalDecision prior(UUID hypothesisId) {
        return prior(hypothesisId, groundedFacts());
    }

    /** Luna SUPPORTED with every mechanism step grounded: enough for a model accept (REL-56). */
    private static VerificationReport.Facts groundedFacts() {
        return new VerificationReport.Facts(
                true,
                false,
                "SUPPORTED",
                RelationType.CONTRIBUTES_TO,
                List.of(),
                List.of(),
                List.of(),
                "OK",
                List.of(VerificationReport.StepSupport.SUPPORTED),
                List.of(),
                false);
    }

    /** Luna UNDETERMINED, a hypothetical step and no relation claim: a plausible channel, nothing more. */
    private static VerificationReport.Facts plausibleOnlyFacts() {
        return new VerificationReport.Facts(
                true,
                false,
                "UNDETERMINED",
                RelationType.CONTRIBUTES_TO,
                List.of(),
                List.of(),
                List.of(),
                "OK",
                List.of(VerificationReport.StepSupport.HYPOTHETICAL),
                List.of(),
                false);
    }

    private static CausalDecision prior(UUID hypothesisId, VerificationReport.Facts facts) {
        return prior(hypothesisId, facts, TemporalOutcome.TEMPORAL_CONFIRMED);
    }

    private static CausalDecision prior(UUID hypothesisId, VerificationReport.Facts facts, TemporalOutcome temporal) {
        var analysisId = UUID.randomUUID();
        var pass = new CheckResult(CheckResult.Verdict.PASS, List.of());
        var report = new VerificationReport(
                hypothesisId, analysisId, "verification-v1", temporal, pass, pass, pass, pass, pass, List.of(), facts);
        return new CausalDecision(
                UUID.randomUUID(),
                1,
                hypothesisId,
                analysisId,
                UUID.randomUUID(),
                1,
                DecisionOutcome.DEFER,
                null,
                null,
                CausalDecision.Authority.POLICY,
                report,
                new DecisionSupportProfile(0, 0, 0, 0, 0, 0, 0, 0, "scoring-v1"),
                List.of(ReasonCode.TEMPORAL_INDETERMINATE),
                "verification-v1",
                "scoring-v1",
                "policy-v1",
                ValidationFingerprint.sha256("input"),
                Instant.EPOCH);
    }

    private static ValidationTransactions transactional() {
        return new ValidationTransactions() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }
        };
    }

    private static final class StaleStore implements CausalDecisionStore {
        private final CausalDecision prior;
        private final RelationHypothesis hypothesis;
        private boolean committed;
        private CausalDecision committedDecision;
        private RelationLifecycle.Transition transition;
        private String statedEvidenceLevel;
        private boolean cycle;

        private StaleStore(CausalDecision prior, RelationHypothesis hypothesis) {
            this.prior = prior;
            this.hypothesis = hypothesis;
        }

        @Override
        public Optional<CausalDecision> findDecision(UUID decisionId) {
            return Optional.of(prior);
        }

        @Override
        public Optional<RelationHypothesis> lockHypothesis(UUID hypothesisId) {
            return Optional.of(hypothesis);
        }

        @Override
        public void commitDecision(CausalDecision decision, RelationLifecycle.Transition transition, Instant now) {
            commitDecision(decision, transition, now, null);
        }

        @Override
        public void commitDecision(
                CausalDecision decision,
                RelationLifecycle.Transition transition,
                Instant now,
                String statedEvidenceLevel) {
            committed = true;
            committedDecision = decision;
            this.transition = transition;
            this.statedEvidenceLevel = statedEvidenceLevel;
        }

        @Override
        public boolean acceptMessage(UUID id, String type, Instant now) {
            throw unsupported();
        }

        @Override
        public void recordInboxOutcome(UUID id, String outcome) {
            throw unsupported();
        }

        @Override
        public Registration registerDiscovery(HypothesisIdentity id, CandidateDiscovery discovery, Instant now) {
            throw unsupported();
        }

        @Override
        public Optional<RelationHypothesis> findHypothesis(UUID id) {
            throw unsupported();
        }

        @Override
        public Optional<CausalDecision> findDecision(
                UUID analysisId, String verification, String scoring, String policy) {
            return Optional.empty();
        }

        @Override
        public boolean analysisDecided(UUID hypothesisId, UUID analysisId) {
            throw unsupported();
        }

        @Override
        public Optional<EventRelation> findRelation(UUID relationId) {
            throw unsupported();
        }

        @Override
        public Optional<EventRelation> currentRelation(UUID hypothesisId) {
            return Optional.empty();
        }

        @Override
        public boolean activationWouldCreateCycle(UUID sourceEventId, UUID targetEventId) {
            return cycle;
        }

        @Override
        public boolean attachAnalysis(UUID id, CandidateDiscovery discovery, UUID analysisId) {
            throw unsupported();
        }

        @Override
        public Registration ensureHypothesis(HypothesisIdentity identity, Instant now) {
            throw unsupported();
        }

        @Override
        public boolean recordReconciliation(HypothesisReconciliation reconciliation) {
            throw unsupported();
        }

        @Override
        public void appendRelationVersion(EventRelation version, String cause, Instant now) {
            throw unsupported();
        }

        @Override
        public boolean bootstrapCompleted() {
            throw unsupported();
        }

        @Override
        public void markBootstrapCompleted(Instant now) {
            throw unsupported();
        }

        private static UnsupportedOperationException unsupported() {
            return new UnsupportedOperationException();
        }
    }

    private static final class NoopPublisher implements RelationDecisionPublisher {
        @Override
        public void decisionCompleted(
                CausalDecision decision, RelationHypothesis hypothesis, EventRelation relation, UUID correlation) {}

        @Override
        public void relationChanged(RelationLifecycle.Change change, EventRelation relation, UUID correlation) {}

        @Override
        public void relationRejected(CausalDecision decision, RelationHypothesis hypothesis, UUID correlation) {}
    }

    private static final class RecordingAudit implements ModelReviewApplicationAudit {
        private Outcome outcome;
        private SemanticState semanticState;
        private SchedulingState schedulingState;
        private String reasonCode;

        @Override
        public void record(
                UUID reviewId, UUID hypothesisId, UUID priorDecisionId, Outcome outcome, Instant recordedAt) {
            this.outcome = outcome;
        }

        @Override
        public void recordOperational(
                UUID reviewId,
                UUID hypothesisId,
                UUID priorDecisionId,
                SemanticState semanticState,
                SchedulingState schedulingState,
                String reasonCode,
                Instant recordedAt) {
            this.outcome = Outcome.OPERATIONAL;
            this.semanticState = semanticState;
            this.schedulingState = schedulingState;
            this.reasonCode = reasonCode;
        }
    }
}
