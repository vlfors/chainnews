package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;

/**
 * Authority on the model-review path. A completed Luna analysis is finalized by
 * its own verification and publication path before a model-review request exists.
 */
public final class FinalReviewAuthority {
    private FinalReviewAuthority() {}

    public static void requireFinal(CausalModelTier tier, boolean escalationRecord) {
        if (tier == CausalModelTier.LUNA) {
            throw new CausalityContractException("Luna does not issue a secondary review verdict");
        }
        if (tier == CausalModelTier.SOL && !escalationRecord) {
            throw new CausalityContractException("Sol overrides Terra only when an escalation record exists");
        }
    }
}
