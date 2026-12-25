package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.EvidenceLevel;
import dev.vlfors.chainnews.validation.internal.domain.RelationEvidenceRef;
import dev.vlfors.chainnews.validation.internal.domain.TemporalOutcome;
import dev.vlfors.chainnews.validation.internal.domain.VerificationReport;

import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * @deprecated Lexical accept gate for schema-1 reviews. A final verdict activates through
 * {@link FinalVerdictActivation}.
 * REL-56: what a model accept needs before it becomes an ACCEPT decision.
 * <ol>
 *   <li>Evidence level REPORTED or SUPPORTED ({@link EvidenceLevel}); a plausible channel alone (HYPOTHESIZED)
 *   stays DEFER.</li>
 *   <li>No earlier model reject of the same hypothesis, unless the evidence changed materially since: an
 *   explicit relation claim from an article mention the rejected decision did not have. A re-analysis after
 *   a restated mention joined an Event is not new evidence.</li>
 * </ol>
 */
@Deprecated
final class ModelAcceptanceGate {
    private ModelAcceptanceGate() {}

    static boolean grounded(VerificationReport report) {
        return EvidenceLevel.of(report) != EvidenceLevel.HYPOTHESIZED;
    }

    /**
     * REL-53: the direction source → target is established by the dates (TEMPORAL_CONFIRMED: the source ends
     * before the target starts) or by an explicit, unhedged article claim of exactly this order.
     */
    static boolean directionEstablished(VerificationReport report) {
        return report.temporalOutcome() == TemporalOutcome.TEMPORAL_CONFIRMED
                || report.facts().explicitClaimOrder();
    }

    /** Whether an earlier model reject still stands against this report. */
    static boolean rejectStands(Optional<CausalDecision> earlierModelReject, VerificationReport current) {
        if (earlierModelReject.isEmpty()) return false;
        var before = claimSources(earlierModelReject.get().verificationReport());
        return before.containsAll(claimSources(current));
    }

    /** Explicit relation claims by the article mention that states them (stable across re-analyses). */
    private static Set<String> claimSources(VerificationReport report) {
        return report.evidenceRefs().stream()
                .filter(RelationEvidenceRef::explicitRelationClaim)
                .map(ref -> ref.articleId() + ":" + ref.mentionId())
                .collect(Collectors.toSet());
    }
}
