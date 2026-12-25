package dev.vlfors.chainnews.causality.internal.adapter.messaging;

import dev.vlfors.chainnews.candidates.targetsets.CandidateTargetSet;
import dev.vlfors.chainnews.candidates.targetsets.CandidateTargetSetPair;
import dev.vlfors.chainnews.causality.internal.application.analysis.CausalityContractException;
import dev.vlfors.chainnews.causality.internal.domain.GroupPair;
import dev.vlfors.chainnews.causality.internal.domain.TargetAnalysisGroup;

/** Maps the public target-set manifest to a target-group; contract violations are permanent. */
public final class TargetSetMapper {
    private TargetSetMapper() {}

    public static TargetAnalysisGroup map(CandidateTargetSet manifest) {
        try {
            return new TargetAnalysisGroup(
                    null,
                    manifest.targetEventId(),
                    manifest.runId(),
                    manifest.targetGeneration(),
                    manifest.selectedSetFingerprint(),
                    manifest.targetEventFactsVersion(),
                    manifest.targetMembershipVersion(),
                    manifest.pairs().stream()
                            .map(pair -> new GroupPair(
                                    pair.candidateId(),
                                    pair.lifecycleVersion(),
                                    pair.evaluationFingerprint(),
                                    pair.sourceEventId(),
                                    pair.rank(),
                                    pair.sourceEventFactsVersion(),
                                    pair.sourceMembershipVersion(),
                                    pair.origin().endsWith(CandidateTargetSetPair.IMPACT_EXPOSURE)
                                            || pair.channels().stream()
                                                    .anyMatch(channel -> CandidateTargetSetPair.IMPACT_EXPOSURE.equals(
                                                                    channel.channel())
                                                            && "SELECTED".equals(channel.quotaDecision()))))
                            .toList(),
                    manifest.correlationId(),
                    manifest.causationId());
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw new CausalityContractException("invalid target-set manifest");
        }
    }
}
