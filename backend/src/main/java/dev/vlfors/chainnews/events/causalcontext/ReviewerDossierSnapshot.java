package dev.vlfors.chainnews.events.causalcontext;

import java.util.List;
import java.util.Objects;

/** One transactionally consistent immutable reviewer input and its freshness vector. */
public record ReviewerDossierSnapshot(
        ReviewerDossierRequest request,
        EventContextResult source,
        EventContextResult target,
        RelationClaimEvidenceSet relationClaims,
        List<DossierDependency> dependencies,
        List<String> evidenceAllowList,
        String dependencyFingerprint,
        String dossierFingerprint) {
    public ReviewerDossierSnapshot {
        Objects.requireNonNull(request);
        Objects.requireNonNull(source);
        Objects.requireNonNull(target);
        Objects.requireNonNull(relationClaims);
        dependencies = List.copyOf(dependencies);
        evidenceAllowList = List.copyOf(evidenceAllowList);
        Objects.requireNonNull(dependencyFingerprint);
        Objects.requireNonNull(dossierFingerprint);
    }
}
