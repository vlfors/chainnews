package dev.vlfors.chainnews.validation.internal.domain;

/**
 * REL-56: how strong the evidence behind a causal decision is, derived only from its verification report.
 * <ul>
 *   <li>{@code HYPOTHESIZED} (A) — «A could have influenced B»: no explicit claim, mechanism not grounded;</li>
 *   <li>{@code REPORTED} (B) — «the source says A caused B»: an explicit relation claim among the evidence;</li>
 *   <li>{@code SUPPORTED} (C) — «the evidence shows how A caused B»: Luna SUPPORTED, every mechanism step
 *   SUPPORTED and no failing mechanism check.</li>
 * </ul>
 * Only REPORTED and SUPPORTED may back an ACCEPT that comes from a model review.
 */
public enum EvidenceLevel {
    HYPOTHESIZED,
    REPORTED,
    SUPPORTED;

    /** @deprecated Derives a level from an explicit claim or a Luna mechanism. A final verdict states its own. */
    @Deprecated
    public static EvidenceLevel of(VerificationReport report) {
        if (groundedMechanism(report)) return SUPPORTED;
        if (explicitRelationClaim(report)) return REPORTED;
        return HYPOTHESIZED;
    }

    /** The same evidence the decision policy checks with {@code RELATION_CLAIM_MISSING}. */
    public static boolean explicitRelationClaim(VerificationReport report) {
        return report.evidenceRefs().stream().anyMatch(RelationEvidenceRef::explicitRelationClaim);
    }

    static boolean groundedMechanism(VerificationReport report) {
        var facts = report.facts();
        return facts.contractSupported()
                && "SUPPORTED".equals(facts.assessmentConclusion())
                && !facts.steps().isEmpty()
                && facts.steps().stream().allMatch(step -> step == VerificationReport.StepSupport.SUPPORTED)
                && report.mechanism().verdict() != CheckResult.Verdict.FAIL;
    }
}
