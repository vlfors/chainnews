package dev.vlfors.chainnews.candidates.internal.application.port;

import dev.vlfors.chainnews.candidates.internal.domain.Fingerprint;

public interface CandidateSearchSettings {
    long configGeneration();

    String searchVersion();

    int topK();

    int auditTopM();
    /** Separate limit for pairs whose source an article claims caused the target; not part of topK. */
    int maxClaimSourcesPerTarget();
    /** IMPLIED article claims ("X rose after Y") also become candidates (D3 revised, REL-26). */
    boolean impliedClaimsEnabled();
    /** Separate limit for IMPLIED claim sources; EXPLICIT sources keep {@link #maxClaimSourcesPerTarget()}. */
    int maxImpliedClaimSourcesPerTarget();
    /** REL-68: one quota for positive propositions. Off keeps the lexical claim channel. */
    boolean propositionV2Enabled();

    int propositionSourceQuota();
    /** REL-71: sources with no stated interval. Zero keeps them out of retrieval. */
    int unknownTimeSourceQuota();
    /** REL-72: impact/exposure channel. Off leaves anchor and proposition selection unchanged. */
    boolean impactExposureEnabled();

    int impactExposureQuota();

    int impactExposureTopN();

    double impactExposureDailyBudgetUsd();
    /** @deprecated REL-124 removed classification-specific admission quotas; retained for config compatibility. */
    @Deprecated
    int unresolvedClassificationQuota();

    Fingerprint configFingerprint();

    Object auditSnapshot();
}
