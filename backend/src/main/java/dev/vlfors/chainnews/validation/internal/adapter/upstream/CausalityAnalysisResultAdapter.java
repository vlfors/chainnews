package dev.vlfors.chainnews.validation.internal.adapter.upstream;

import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisDetail;
import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisResultReader;
import dev.vlfors.chainnews.validation.internal.application.port.AssessmentDetail;
import dev.vlfors.chainnews.validation.internal.application.port.CausalAnalysisResultLookup;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/** Reads the exact detail through the public {@code causality :: analysis-results} interface only. */
@Component
class CausalityAnalysisResultAdapter implements CausalAnalysisResultLookup {
    private final CausalAnalysisResultReader reader;

    CausalityAnalysisResultAdapter(CausalAnalysisResultReader reader) {
        this.reader = reader;
    }

    @Override
    public Optional<AssessmentDetail> find(UUID analysisId) {
        return reader.findByAnalysisId(analysisId).map(CausalityAnalysisResultAdapter::map);
    }

    static AssessmentDetail map(CausalAnalysisDetail detail) {
        var temporal = detail.temporal();
        return new AssessmentDetail(
                detail.contractVersion(),
                detail.analysisId(),
                detail.hypothesisId(),
                detail.relationFamily(),
                detail.candidateId(),
                detail.candidateLifecycleVersion(),
                detail.evaluationFingerprint(),
                detail.runId(),
                detail.targetGeneration(),
                detail.sourceEventId(),
                detail.targetEventId(),
                snapshot(detail.source()),
                snapshot(detail.target()),
                detail.inputFingerprint(),
                detail.contextFingerprint(),
                temporal == null
                        ? null
                        : new AssessmentDetail.Temporal(
                                temporal.relation(),
                                temporal.plausibility(),
                                temporal.gapSeconds(),
                                temporal.reasonCodes(),
                                temporal.policyVersion()),
                detail.recommendedRelationType(),
                detail.assessmentConclusion(),
                detail.reasonCodes(),
                detail.confidence(),
                detail.mechanismChain().stream()
                        .map(step -> new AssessmentDetail.Step(
                                step.sequence(),
                                step.stepRef(),
                                step.causeRef(),
                                step.effectRef(),
                                step.change(),
                                step.evidenceIds(),
                                step.support()))
                        .toList(),
                detail.evidenceLinks().stream()
                        .map(link -> new AssessmentDetail.Link(
                                link.evidenceId(),
                                link.evidenceRole(),
                                link.position(),
                                link.targetKind(),
                                link.targetRef(),
                                link.assertionMode(),
                                link.strength()))
                        .toList(),
                detail.alternativeCauses().stream()
                        .map(alternative -> new AssessmentDetail.Alternative(
                                alternative.description(),
                                alternative.evidenceIds(),
                                alternative.relativePlausibility()))
                        .toList(),
                detail.uncertaintyCodes(),
                detail.uncertainties(),
                detail.evidenceCatalog().stream()
                        .map(item -> new AssessmentDetail.CatalogEvidence(
                                item.eventId(),
                                item.evidenceId(),
                                item.mentionId(),
                                item.articleId(),
                                item.publisherKey(),
                                item.provenanceFingerprint(),
                                item.membershipVersion(),
                                item.baseline(),
                                item.publishedAt(),
                                item.statement(),
                                item.kind(),
                                item.claimId(),
                                item.causeEventId(),
                                item.effectEventId(),
                                item.claimKind(),
                                item.hedged(),
                                item.claimBindingState(),
                                item.canonicalClaimEvidence(),
                                item.authorPresentsAsExplanation(),
                                item.polarity()))
                        .toList(),
                detail.qualityStatus(),
                detail.completedAt());
    }

    private static AssessmentDetail.EventSnapshot snapshot(CausalAnalysisDetail.EventSnapshot snapshot) {
        return snapshot == null
                ? null
                : new AssessmentDetail.EventSnapshot(
                        snapshot.eventId(),
                        snapshot.factsVersion(),
                        snapshot.factsFingerprint(),
                        snapshot.eventType(),
                        snapshot.start(),
                        snapshot.endExclusive(),
                        snapshot.granularity(),
                        snapshot.lifecycle(),
                        snapshot.membershipVersion(),
                        snapshot.evidenceBaseline());
    }
}
