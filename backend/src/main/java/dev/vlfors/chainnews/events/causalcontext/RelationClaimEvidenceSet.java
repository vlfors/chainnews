package dev.vlfors.chainnews.events.causalcontext;

import java.util.List;
import java.util.Objects;

/**
 * Current relation claims between the two Events of {@code pair}, in both directions, ordered by
 * claim id. Empty when no active link joins them. The fingerprint changes whenever the set does.
 */
public record RelationClaimEvidenceSet(
        EventPairRequest pair, String evidenceSetFingerprint, List<RelationClaimEvidence> claims) {
    public RelationClaimEvidenceSet {
        Objects.requireNonNull(pair, "pair must not be null");
        Objects.requireNonNull(evidenceSetFingerprint, "evidenceSetFingerprint must not be null");
        claims = List.copyOf(Objects.requireNonNull(claims, "claims must not be null"));
    }
}
