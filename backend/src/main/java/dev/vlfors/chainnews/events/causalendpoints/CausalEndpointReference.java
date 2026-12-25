package dev.vlfors.chainnews.events.causalendpoints;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/** Stable public reference to one causal endpoint before or after canonical Event binding. */
public record CausalEndpointReference(
        UUID endpointId,
        Kind kind,
        List<UUID> mentionIds,
        UUID eventId,
        long sourceRevision,
        String materialFingerprint) {
    private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");

    public CausalEndpointReference {
        Objects.requireNonNull(endpointId, "endpointId must not be null");
        Objects.requireNonNull(kind, "kind must not be null");
        mentionIds = List.copyOf(Objects.requireNonNull(mentionIds, "mentionIds must not be null"));
        if (mentionIds.isEmpty()) throw new IllegalArgumentException("mentionIds must not be empty");
        if (kind == Kind.MENTION && eventId != null) {
            throw new IllegalArgumentException("MENTION endpoint cannot have eventId");
        }
        if (kind == Kind.EVENT && eventId == null) {
            throw new IllegalArgumentException("EVENT endpoint requires eventId");
        }
        if (sourceRevision <= 0) throw new IllegalArgumentException("sourceRevision must be positive");
        if (materialFingerprint == null || !SHA256.matcher(materialFingerprint).matches()) {
            throw new IllegalArgumentException("materialFingerprint must be SHA-256");
        }
    }

    public enum Kind {
        MENTION,
        EVENT
    }
}
