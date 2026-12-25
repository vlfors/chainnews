package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.candidates.targetsets.CandidateOpenHypothesisChanged;
import dev.vlfors.chainnews.causality.analysisresults.CausalEndpointSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisSnapshot;
import dev.vlfors.chainnews.causality.internal.application.temporal.TemporalRelationAnalyzer;
import dev.vlfors.chainnews.causality.internal.domain.EventTime;
import dev.vlfors.chainnews.causality.internal.domain.TemporalAssessment;

import java.util.UUID;

/** Shared, deterministic check of a discovered pair before the first model call. */
public final class PairAdmission {
    static final String VERSION = "pair-admission-v7-directed";
    private static final TemporalRelationAnalyzer TEMPORAL =
            new TemporalRelationAnalyzer(TemporalRelationAnalyzer.POLICY_VERSION);

    enum Block {
        UNRESOLVED_ENDPOINT,
        SELF_PAIR,
        MISSING_GROUNDED_CONTEXT,
        TEMPORAL_INCOMPATIBLE,
        NO_PAIR_SPECIFIC_SIGNAL
    }

    private PairAdmission() {}

    public static boolean hasOpenPairSignal(CausalHypothesisSnapshot snapshot) {
        return !snapshot.sourceClaimIds().isEmpty()
                || snapshot.discoveryChannels().contains(CandidateOpenHypothesisChanged.IMPACT_EXPOSURE);
    }

    public static boolean openAdmissible(CausalHypothesisSnapshot snapshot) {
        return openBlock(snapshot, openTiming(snapshot)) == null;
    }

    static Block openBlock(CausalHypothesisSnapshot snapshot, TemporalAssessment timing) {
        return block(
                snapshot.source().eventId(),
                snapshot.target().eventId(),
                !snapshot.source().evidence().isEmpty(),
                !snapshot.target().evidence().isEmpty(),
                timing.plausibility() == TemporalAssessment.Plausibility.INCOMPATIBLE,
                hasOpenPairSignal(snapshot));
    }

    static TemporalAssessment openTiming(CausalHypothesisSnapshot snapshot) {
        return TEMPORAL.assess(endpointTime(snapshot.source()), endpointTime(snapshot.target()));
    }

    static EventTime endpointTime(CausalEndpointSnapshot endpoint) {
        EventTime.Granularity granularity;
        try {
            granularity = EventTime.Granularity.valueOf(endpoint.time().granularity());
        } catch (IllegalArgumentException unknown) {
            granularity = EventTime.Granularity.UNKNOWN;
        }
        EventTime.Lifecycle lifecycle;
        try {
            lifecycle = EventTime.Lifecycle.valueOf(endpoint.modality());
        } catch (IllegalArgumentException unknown) {
            lifecycle = EventTime.Lifecycle.UNKNOWN;
        }
        var end = endpoint.time().endExclusive();
        if (endpoint.time().start() != null && endpoint.time().start().equals(end)) end = null;
        return new EventTime(endpoint.time().start(), end, granularity, lifecycle);
    }

    static Block block(
            UUID source,
            UUID target,
            boolean sourceGrounded,
            boolean targetGrounded,
            boolean impossibleOrder,
            boolean pairSpecificSignal) {
        if (source == null || target == null) return Block.UNRESOLVED_ENDPOINT;
        if (source.equals(target)) return Block.SELF_PAIR;
        if (!sourceGrounded || !targetGrounded) return Block.MISSING_GROUNDED_CONTEXT;
        if (impossibleOrder) return Block.TEMPORAL_INCOMPATIBLE;
        return pairSpecificSignal ? null : Block.NO_PAIR_SPECIFIC_SIGNAL;
    }
}
