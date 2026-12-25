package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;

import java.util.List;
import java.util.Objects;

/** Schema-valid decoded response, still in batch-local refs and not yet semantically validated. */
public record AnalysisBatchOutput(List<OutputGroup> groups, List<CrossGroupObservation> observations, ProviderCall call)
        implements RelationAnalysisOutput {
    public AnalysisBatchOutput {
        groups = List.copyOf(groups);
        observations = List.copyOf(observations);
        Objects.requireNonNull(call, "call must not be null");
    }

    public record OutputGroup(
            String groupRef,
            List<OutputPair> pairs,
            List<String> comparativeOrder,
            List<String> competingCauses,
            List<List<String>> jointInfluenceSets,
            List<String> uncertainties) {
        public OutputGroup {
            pairs = List.copyOf(pairs);
            comparativeOrder = List.copyOf(comparativeOrder);
            competingCauses = List.copyOf(competingCauses);
            jointInfluenceSets = jointInfluenceSets.stream().map(List::copyOf).toList();
            uncertainties = List.copyOf(uncertainties);
        }
    }

    public record OutputPair(String candidateRef, CausalAssessment assessment) {}

    public record CrossGroupObservation(String text, List<String> groupRefs, List<String> candidateRefs) {
        public CrossGroupObservation {
            groupRefs = List.copyOf(groupRefs);
            candidateRefs = List.copyOf(candidateRefs);
        }
    }
}
