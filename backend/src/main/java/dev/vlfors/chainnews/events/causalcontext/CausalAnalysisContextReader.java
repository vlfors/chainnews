package dev.vlfors.chainnews.events.causalcontext;

import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;

/** Bulk exact-version Event context; never substitutes the latest state for a requested version. */
public interface CausalAnalysisContextReader {
    int CONTRACT_VERSION = 3;

    /** True once every Event that predates history has its baseline recorded. */
    boolean historyReady();

    /** One result per distinct request, in request order. */
    List<EventContextResult> read(Collection<EventContextRequest> requests);

    /**
     * Current article relation claims for each distinct pair, in request order. Claims come from
     * active Event-level links only: the latest extraction run, not negated, both sides assigned.
     */
    List<RelationClaimEvidenceSet> findRelationClaims(Collection<EventPairRequest> pairs);

    /** Context, claims and identity dependencies read under one repeatable-read snapshot. */
    default List<ReviewerDossierSnapshot> readDossiers(Collection<ReviewerDossierRequest> requests) {
        throw new UnsupportedOperationException("atomic reviewer dossier is not implemented");
    }

    /** Rechecks current material after the provider call, outside the original read transaction. */
    default boolean dossiersCurrent(Collection<ReviewerDossierSnapshot> snapshots) {
        return true;
    }

    /**
     * Rechecks and locks the dossier's source-of-truth rows until the caller's transaction commits.
     * Production callers use this immediately before persisting a result.
     */
    default boolean lockDossiersCurrent(Collection<ReviewerDossierVersion> versions) {
        var expected = versions.stream()
                .collect(Collectors.toMap(ReviewerDossierVersion::request, ReviewerDossierVersion::dossierFingerprint));
        var current = readDossiers(expected.keySet()).stream()
                .collect(Collectors.toMap(
                        ReviewerDossierSnapshot::request, ReviewerDossierSnapshot::dossierFingerprint));
        return expected.equals(current);
    }
}
