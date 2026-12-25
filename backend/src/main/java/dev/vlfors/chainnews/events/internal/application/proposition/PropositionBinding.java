package dev.vlfors.chainnews.events.internal.application.proposition;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Pure state decision for reversible mention-level proposition binding. */
public final class PropositionBinding {
    private PropositionBinding() {}

    public enum State {
        PENDING,
        PARTIAL,
        BOUND,
        CONFLICTED,
        SUPERSEDED
    }

    public record Side(Optional<UUID> eventId, Optional<Long> assignmentVersion, String endpointFingerprint) {
        public Side {
            eventId = Objects.requireNonNull(eventId, "eventId must not be null");
            assignmentVersion = Objects.requireNonNull(assignmentVersion, "assignmentVersion must not be null");
            Objects.requireNonNull(endpointFingerprint, "endpointFingerprint must not be null");
            if (eventId.isPresent() != assignmentVersion.isPresent()) {
                throw new IllegalArgumentException("event and assignment version must be present together");
            }
        }
    }

    public record Decision(
            State state,
            Optional<UUID> causeEventId,
            Optional<UUID> effectEventId,
            Optional<Long> causeAssignmentVersion,
            Optional<Long> effectAssignmentVersion,
            String reasonCode,
            String fingerprint) {}

    public static Decision decide(UUID propositionId, Side cause, Side effect, boolean superseded) {
        Objects.requireNonNull(propositionId, "propositionId must not be null");
        var state = superseded
                ? State.SUPERSEDED
                : cause.eventId().isEmpty() && effect.eventId().isEmpty()
                        ? State.PENDING
                        : cause.eventId().isEmpty() || effect.eventId().isEmpty()
                                ? State.PARTIAL
                                : cause.eventId()
                                                .orElseThrow()
                                                .equals(effect.eventId().orElseThrow())
                                        ? State.CONFLICTED
                                        : State.BOUND;
        var reason = switch (state) {
            case PENDING -> "BOTH_ENDPOINTS_UNASSIGNED";
            case PARTIAL -> "ONE_ENDPOINT_UNASSIGNED";
            case BOUND -> "BOTH_ENDPOINTS_ASSIGNED";
            case CONFLICTED -> "SELF_PAIR_BINDING";
            case SUPERSEDED -> "SOURCE_REVISION_SUPERSEDED";
        };
        var canonical = propositionId + "|" + state + "|"
                + cause.eventId().map(UUID::toString).orElse("-") + "@"
                + cause.assignmentVersion().map(Object::toString).orElse("-") + "|"
                + effect.eventId().map(UUID::toString).orElse("-") + "@"
                + effect.assignmentVersion().map(Object::toString).orElse("-") + "|"
                + cause.endpointFingerprint() + "|" + effect.endpointFingerprint();
        return new Decision(
                state,
                cause.eventId(),
                effect.eventId(),
                cause.assignmentVersion(),
                effect.assignmentVersion(),
                reason,
                hash(canonical));
    }

    private static String hash(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
