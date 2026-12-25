package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * REL-77 counts for one article: how many propositions were expected, returned by the model,
 * decoded, accepted, and rejected, with a machine-readable reason for each rejection.
 */
public record PropositionFunnel(
        int expected, int returned, int decoded, int accepted, int rejected, Map<String, Integer> rejectionReasons) {
    public PropositionFunnel {
        if (expected < 0 || returned < 0 || decoded < 0 || accepted < 0 || rejected < 0) {
            throw new IllegalArgumentException("proposition funnel counts must not be negative");
        }
        rejectionReasons = Map.copyOf(new TreeMap<>(rejectionReasons));
    }

    public static PropositionFunnel of(
            int expected, int returned, List<RelationClaimDraft> decoded, RelationClaimValidator.Outcome outcome) {
        var reasons = new TreeMap<String, Integer>();
        outcome.rejected().forEach(item -> reasons.merge(item.reason(), 1, Integer::sum));
        return new PropositionFunnel(
                expected,
                returned,
                decoded.size(),
                outcome.claims().size(),
                outcome.rejected().size(),
                reasons);
    }

    /** Records a pass failure without discarding the claims already accepted. */
    public static PropositionFunnel noted(PropositionFunnel funnel, String reason) {
        var reasons = new TreeMap<>(funnel.rejectionReasons());
        reasons.merge(reason, 1, Integer::sum);
        return new PropositionFunnel(
                funnel.expected(), funnel.returned(), funnel.decoded(), funnel.accepted(), funnel.rejected(), reasons);
    }

    /** Keeps the rejection that triggered a repair even when the repaired response no longer has it. */
    public static PropositionFunnel audited(PropositionFunnel trigger, PropositionFunnel kept) {
        var reasons = new TreeMap<>(kept.rejectionReasons());
        trigger.rejectionReasons().forEach((reason, count) -> reasons.merge(reason, count, Math::max));
        return new PropositionFunnel(
                kept.expected(), kept.returned(), kept.decoded(), kept.accepted(), kept.rejected(), reasons);
    }
}
