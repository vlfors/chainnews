package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.domain.EvidenceLevel;
import dev.vlfors.chainnews.validation.internal.domain.PublicationState;
import dev.vlfors.chainnews.validation.internal.domain.SchedulingState;
import dev.vlfors.chainnews.validation.internal.domain.SemanticState;

import java.util.Objects;

/** Pure REL-113 state matrix. It never turns an operational state into a semantic verdict. */
public final class PublicationEligibility {
    private PublicationEligibility() {}

    public static PublicationState decide(
            SemanticState semantic,
            SchedulingState scheduling,
            EvidenceLevel evidence,
            boolean currentMaterial,
            boolean authorityEnabled,
            boolean active) {
        Objects.requireNonNull(semantic);
        Objects.requireNonNull(scheduling);
        Objects.requireNonNull(evidence);
        if (!currentMaterial || active && semantic != SemanticState.ACCEPTED) return PublicationState.REVOKED;
        var eligible = semantic == SemanticState.ACCEPTED
                && scheduling == SchedulingState.COMPLETED
                && (evidence == EvidenceLevel.REPORTED || evidence == EvidenceLevel.SUPPORTED);
        if (!eligible || !authorityEnabled) return PublicationState.SHADOW;
        return active ? PublicationState.ACTIVE : PublicationState.ELIGIBLE;
    }
}
