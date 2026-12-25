package dev.vlfors.chainnews.validation.internal.application.casefile;

import dev.vlfors.chainnews.validation.acceptedrelations.EventRelationView;
import dev.vlfors.chainnews.validation.acceptedrelations.RelationCaseFile;
import dev.vlfors.chainnews.validation.acceptedrelations.RelationCaseFileReader;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPathReader;
import dev.vlfors.chainnews.validation.internal.application.port.AssessmentDetail;
import dev.vlfors.chainnews.validation.internal.application.port.CausalAnalysisResultLookup;
import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTransactions;
import dev.vlfors.chainnews.validation.internal.domain.DecisionSupportProfile;
import dev.vlfors.chainnews.validation.internal.domain.EventRelation;
import dev.vlfors.chainnews.validation.internal.domain.RelationEvidenceRef;

import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Read-only case file of a relation: the decision basis stored by validation plus the exact
 * immutable assessment detail it was decided on. Statements come only from that detail.
 */
public final class ReadRelationCaseFile implements RelationCaseFileReader {
    private final CausalDecisionStore store;
    private final CausalAnalysisResultLookup reader;
    private final ValidationTransactions transactions;
    private final MediatedCausalPathReader paths;

    public ReadRelationCaseFile(
            CausalDecisionStore store, CausalAnalysisResultLookup reader, ValidationTransactions transactions) {
        this(store, reader, transactions, MediatedCausalPathReader.NONE);
    }

    public ReadRelationCaseFile(
            CausalDecisionStore store,
            CausalAnalysisResultLookup reader,
            ValidationTransactions transactions,
            MediatedCausalPathReader paths) {
        this.store = Objects.requireNonNull(store);
        this.reader = Objects.requireNonNull(reader);
        this.transactions = Objects.requireNonNull(transactions);
        this.paths = Objects.requireNonNull(paths);
    }

    @Override
    public Optional<RelationCaseFile> find(UUID relationId) {
        return transactions.inTransaction(() -> store.findRelation(relationId).flatMap(this::caseFile));
    }

    private Optional<RelationCaseFile> caseFile(EventRelation relation) {
        var hypothesis = store.findHypothesis(relation.hypothesisId()).orElseThrow();
        var decision = store.findDecision(relation.decisionId()).orElseThrow();
        var detail = reader.find(relation.analysisId());
        var report = decision.verificationReport();
        var statements = new HashMap<String, String>();
        detail.ifPresent(it ->
                it.evidenceCatalog().forEach(item -> statements.putIfAbsent(item.evidenceId(), item.statement())));
        var evidence = report.evidenceRefs().stream()
                .map(ref -> evidence(ref, statements.get(ref.evidenceId())))
                .toList();
        var temporal = detail.map(AssessmentDetail::temporal);
        var mediation = paths.findForRelation(relation.relationId(), relation.relationVersion())
                .map(path -> path.mediation().name())
                .orElse("UNKNOWN");
        return Optional.of(new RelationCaseFile(
                view(relation, null, null, mediation),
                new RelationCaseFile.Hypothesis(
                        hypothesis.hypothesisId(),
                        hypothesis.identity().sourceEventId(),
                        hypothesis.identity().targetEventId(),
                        hypothesis.identity().relationFamily().name(),
                        hypothesis.status().name(),
                        hypothesis.revision()),
                detail.map(it -> event(it.source())).orElse(null),
                detail.map(it -> event(it.target())).orElse(null),
                decision.recommendedRelationType() == null
                        ? null
                        : decision.recommendedRelationType().name(),
                detail.map(AssessmentDetail::assessmentConclusion).orElse(null),
                new RelationCaseFile.Temporal(
                        report.temporalOutcome().name(),
                        temporal.map(AssessmentDetail.Temporal::relation).orElse(null),
                        temporal.map(AssessmentDetail.Temporal::plausibility).orElse(null),
                        temporal.map(AssessmentDetail.Temporal::policyVersion).orElse(null),
                        report.verificationPolicyVersion()),
                detail.map(it -> it.mechanismChain().stream()
                                .map(step -> new RelationCaseFile.MechanismStep(
                                        step.sequence(),
                                        step.causeRef(),
                                        step.effectRef(),
                                        step.change(),
                                        step.support(),
                                        step.evidenceIds()))
                                .toList())
                        .orElse(List.of()),
                evidence.stream().filter(it -> "SUPPORTS".equals(it.position())).toList(),
                evidence.stream()
                        .filter(it -> "WEAKENS".equals(it.position()) || "CONTRADICTS".equals(it.position()))
                        .toList(),
                evidence.stream()
                        .filter(it -> "CONTEXT_ONLY".equals(it.position()))
                        .toList(),
                detail.map(it -> it.alternativeCauses().stream()
                                .map(alternative -> new RelationCaseFile.Alternative(
                                        alternative.description(), alternative.relativePlausibility()))
                                .toList())
                        .orElse(List.of()),
                detail.map(AssessmentDetail::uncertaintyCodes).orElse(List.of()),
                detail.map(AssessmentDetail::uncertainties).orElse(List.of()),
                new RelationCaseFile.Decision(
                        decision.decisionId(),
                        decision.decisionVersion(),
                        decision.outcome().name(),
                        decision.authority().name(),
                        decision.reasonCodes().stream().map(Enum::name).toList(),
                        decision.supportProfile().supportScore(),
                        DecisionSupportProfile.SCORE_KIND,
                        decision.verificationPolicyVersion(),
                        decision.scoringPolicyVersion(),
                        decision.decisionPolicyVersion(),
                        decision.decidedAt())));
    }

    private static RelationCaseFile.Evidence evidence(RelationEvidenceRef ref, String statement) {
        return new RelationCaseFile.Evidence(
                ref.evidenceId(),
                ref.eventId(),
                ref.articleId(),
                ref.mentionId(),
                ref.publisherKey(),
                ref.evidenceRole().name(),
                ref.position().name(),
                ref.targetKind().name(),
                ref.targetRef(),
                ref.assertionMode().name(),
                ref.strength().name(),
                ref.resolutionStatus().name(),
                ref.resolved() ? statement : null);
    }

    private static RelationCaseFile.Event event(AssessmentDetail.EventSnapshot snapshot) {
        return snapshot == null
                ? null
                : new RelationCaseFile.Event(
                        snapshot.eventId(),
                        snapshot.factsVersion(),
                        snapshot.eventType(),
                        snapshot.start(),
                        snapshot.endExclusive(),
                        snapshot.granularity(),
                        snapshot.lifecycle());
    }

    public static EventRelationView view(EventRelation relation) {
        return new EventRelationView(
                relation.relationId(),
                relation.relationVersion(),
                relation.hypothesisId(),
                relation.sourceEventId(),
                relation.targetEventId(),
                relation.relationType().name(),
                relation.status().name(),
                relation.decisionId(),
                relation.decisionVersion(),
                relation.analysisId(),
                relation.supportScore(),
                DecisionSupportProfile.SCORE_KIND,
                relation.scoringPolicyVersion(),
                relation.decisionPolicyVersion(),
                relation.validFrom(),
                relation.validUntil(),
                relation.supersedesVersion());
    }

    public static EventRelationView view(EventRelation relation, String evidenceLevel, Integer finalVerdictVersion) {
        return view(relation, evidenceLevel, finalVerdictVersion, "UNKNOWN");
    }

    public static EventRelationView view(
            EventRelation relation, String evidenceLevel, Integer finalVerdictVersion, String mediation) {
        var view = view(relation);
        return new EventRelationView(
                view.relationId(),
                view.relationVersion(),
                view.hypothesisId(),
                view.sourceEventId(),
                view.targetEventId(),
                view.relationType(),
                view.status(),
                view.decisionId(),
                view.decisionVersion(),
                view.analysisId(),
                view.supportScore(),
                view.scoreKind(),
                view.scoringPolicyVersion(),
                view.decisionPolicyVersion(),
                view.validFrom(),
                view.validUntil(),
                view.supersedesVersion(),
                evidenceLevel,
                finalVerdictVersion,
                mediation);
    }
}
