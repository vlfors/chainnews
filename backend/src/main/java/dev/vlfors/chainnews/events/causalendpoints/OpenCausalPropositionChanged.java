package dev.vlfors.chainnews.events.causalendpoints;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Additive v3 fact for an explicit causal proposition. A pending proposition may have one or two
 * unresolved mention endpoints; {@code PROMOTED} keeps the same logical hypothesis active after
 * both mentions are technically promoted to Events. Admissible Events are resolution hints only.
 */
public record OpenCausalPropositionChanged(
        UUID messageId,
        UUID bindingId,
        UUID propositionId,
        String status,
        CausalEndpointReference source,
        CausalEndpointReference target,
        List<UUID> admissibleEventIds,
        String bindingFingerprint,
        long bindingVersion,
        UUID correlationId,
        UUID causationId,
        Instant occurredAt,
        int schemaVersion) {
    public static final String EVENT_TYPE = "open-causal-proposition.changed";
    public static final String TOPIC = "open-causal-proposition.changed.v1";
    public static final int CURRENT_SCHEMA_VERSION = 1;
    private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");

    public OpenCausalPropositionChanged {
        Objects.requireNonNull(messageId, "messageId must not be null");
        Objects.requireNonNull(bindingId, "bindingId must not be null");
        Objects.requireNonNull(propositionId, "propositionId must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(source, "source must not be null");
        Objects.requireNonNull(target, "target must not be null");
        admissibleEventIds = List.copyOf(Objects.requireNonNull(admissibleEventIds));
        if (source.endpointId().equals(target.endpointId())) throw new IllegalArgumentException("self endpoint pair");
        if (!SHA256.matcher(bindingFingerprint).matches()) {
            throw new IllegalArgumentException("bindingFingerprint must be SHA-256");
        }
        if (bindingVersion <= 0) throw new IllegalArgumentException("bindingVersion must be positive");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(causationId, "causationId must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        if (schemaVersion != CURRENT_SCHEMA_VERSION) throw new IllegalArgumentException("unsupported schemaVersion");
        if ("PROMOTED".equals(status)) {
            if (source.kind() != CausalEndpointReference.Kind.EVENT
                    || target.kind() != CausalEndpointReference.Kind.EVENT) {
                throw new IllegalArgumentException("a promoted proposition has two Event endpoints");
            }
        } else if ("PENDING_BOTH_BINDING".equals(status)) {
            if (source.kind() != CausalEndpointReference.Kind.MENTION
                    || target.kind() != CausalEndpointReference.Kind.MENTION) {
                throw new IllegalArgumentException("a both-pending proposition has two MENTION endpoints");
            }
        } else if (!"RETIRED".equals(status) && source.kind() == target.kind()) {
            throw new IllegalArgumentException("a one-side pending proposition has one MENTION and one EVENT");
        }
    }

    public boolean active() {
        return !"RETIRED".equals(status);
    }
}
