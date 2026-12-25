package dev.vlfors.chainnews.causality.causalpaths;

import java.util.Objects;
import java.util.UUID;

/** One immutable endpoint/evidence snapshot to inspect for bounded multi-step mechanisms. */
public record CausalPathRequest(
        UUID runId,
        Endpoint source,
        Endpoint target,
        String materialFingerprint,
        UUID correlationId,
        UUID causationId) {
    public CausalPathRequest {
        Objects.requireNonNull(runId);
        Objects.requireNonNull(source);
        Objects.requireNonNull(target);
        Objects.requireNonNull(materialFingerprint);
        Objects.requireNonNull(correlationId);
        Objects.requireNonNull(causationId);
        if (source.eventId().equals(target.eventId())) throw new IllegalArgumentException("path endpoints must differ");
        if (!materialFingerprint.matches("^[0-9a-f]{64}$")) {
            throw new IllegalArgumentException("materialFingerprint must be sha-256 hex");
        }
    }

    public record Endpoint(UUID eventId, long factsVersion, long membershipVersion) {
        public Endpoint {
            Objects.requireNonNull(eventId);
            if (factsVersion <= 0 || membershipVersion < 0) {
                throw new IllegalArgumentException("invalid endpoint versions");
            }
        }
    }
}
