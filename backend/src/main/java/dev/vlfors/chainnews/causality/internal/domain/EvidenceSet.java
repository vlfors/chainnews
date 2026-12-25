package dev.vlfors.chainnews.causality.internal.domain;

import java.util.List;
import java.util.Objects;

/**
 * Evidence actually used for an Event: {@code membershipVersion} may exceed the requested one
 * only when {@code baseline} marks a version that predates history.
 */
public record EvidenceSet(
        long requestedMembershipVersion,
        long membershipVersion,
        String evidenceSetFingerprint,
        boolean baseline,
        List<EvidenceItem> items) {
    public EvidenceSet {
        CausalFingerprint.require(evidenceSetFingerprint, "evidenceSetFingerprint");
        if (!baseline && membershipVersion != requestedMembershipVersion) {
            throw new IllegalArgumentException("exact evidence must use the requested membership version");
        }
        items = List.copyOf(Objects.requireNonNull(items, "items must not be null"));
    }
}
