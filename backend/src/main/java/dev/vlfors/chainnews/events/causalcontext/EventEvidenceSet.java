package dev.vlfors.chainnews.events.causalcontext;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Evidence of one Event membership version. {@code baseline} is true when the requested
 * version predates history and the earliest recorded set is returned instead; the actually
 * used {@code membershipVersion} is then larger than the requested one.
 */
public record EventEvidenceSet(
        UUID eventId,
        long requestedMembershipVersion,
        long membershipVersion,
        String evidenceSetFingerprint,
        boolean baseline,
        List<EventEvidenceItem> items) {
    public EventEvidenceSet {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(evidenceSetFingerprint, "evidenceSetFingerprint must not be null");
        items = List.copyOf(Objects.requireNonNull(items, "items must not be null"));
    }
}
