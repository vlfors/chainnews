package dev.vlfors.chainnews.events.internal.application.proposition;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * REL-78: a semantic proposition stays visible when exactly one side has a canonical Event.
 * The unresolved side keeps a bounded set of admissible Events and is never declared to be one of them.
 * A pending binding is discovery evidence. It does not activate a relation.
 */
public final class PendingPropositionBinding {
    public static final int MAX_ALTERNATIVES = 3;
    public static final String PENDING_CAUSE = "PENDING_CAUSE_BINDING";
    public static final String PENDING_EFFECT = "PENDING_EFFECT_BINDING";
    public static final String RETIRED = "RETIRED";

    private PendingPropositionBinding() {}

    public record Side(UUID mentionId, UUID eventId) {
        public Side {
            Objects.requireNonNull(mentionId, "mentionId must not be null");
        }

        boolean resolved() {
            return eventId != null;
        }
    }

    public record Decision(
            UUID propositionId,
            String status,
            UUID resolvedEventId,
            UUID unresolvedMentionId,
            String unresolvedSide,
            List<UUID> admissibleEventIds,
            String fingerprint) {
        public Decision {
            Objects.requireNonNull(propositionId, "propositionId must not be null");
            Objects.requireNonNull(resolvedEventId, "resolvedEventId must not be null");
            Objects.requireNonNull(unresolvedMentionId, "unresolvedMentionId must not be null");
            admissibleEventIds = List.copyOf(admissibleEventIds);
            if (!PENDING_CAUSE.equals(status) && !PENDING_EFFECT.equals(status)) {
                throw new IllegalArgumentException("pending status is required");
            }
            if (admissibleEventIds.size() > MAX_ALTERNATIVES
                    || admissibleEventIds.contains(resolvedEventId)
                    || admissibleEventIds.stream().distinct().count() != admissibleEventIds.size()) {
                throw new IllegalArgumentException("admissible events must be a bounded distinct set");
            }
        }

        public boolean activatesRelation() {
            return false;
        }
    }

    public record Resolution(String status, String canonicalFingerprint, boolean reanalyse) {}

    public static Optional<Decision> decide(UUID propositionId, Side cause, Side effect, List<UUID> admissible) {
        if (cause.resolved() == effect.resolved()) return Optional.empty();
        var causeUnresolved = !cause.resolved();
        var resolved = causeUnresolved ? effect.eventId() : cause.eventId();
        var unresolved = causeUnresolved ? cause : effect;
        var bounded = admissible.stream()
                .filter(Objects::nonNull)
                .filter(id -> !id.equals(resolved))
                .distinct()
                .limit(MAX_ALTERNATIVES)
                .toList();
        var status = causeUnresolved ? PENDING_CAUSE : PENDING_EFFECT;
        var side = causeUnresolved ? "CAUSE" : "EFFECT";
        var fingerprint = fingerprint(propositionId, status, resolved, unresolved.mentionId(), bounded);
        return Optional.of(
                new Decision(propositionId, status, resolved, unresolved.mentionId(), side, bounded, fingerprint));
    }

    public static Resolution resolve(Decision pending, UUID resolvedEventId, String previousCanonicalFingerprint) {
        if (resolvedEventId.equals(pending.resolvedEventId())) {
            throw new IllegalArgumentException("a resolved side cannot be the same event as the already bound side");
        }
        var canonical = fingerprint(
                pending.propositionId(), "CANONICAL", pending.resolvedEventId(), resolvedEventId, List.of());
        return new Resolution(RETIRED, canonical, !canonical.equals(previousCanonicalFingerprint));
    }

    private static String fingerprint(UUID propositionId, String status, UUID left, Object right, List<UUID> extra) {
        var canonical = "pending-proposition-v1|" + status + "|" + propositionId + "|" + left + "|" + right + "|"
                + extra.stream()
                        .map(UUID::toString)
                        .sorted()
                        .reduce((a, b) -> a + "," + b)
                        .orElse("");
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
