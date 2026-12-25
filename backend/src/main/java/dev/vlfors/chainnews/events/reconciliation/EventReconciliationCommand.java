package dev.vlfors.chainnews.events.reconciliation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Immutable merge/split intent. Delivery progress is stored separately from this semantic command. */
public record EventReconciliationCommand(
        UUID operationId,
        long operationVersion,
        Kind kind,
        String reasonCode,
        String policyVersion,
        String operationFingerprint,
        List<Move> moves,
        UUID correlationId,
        UUID causationId,
        Instant createdAt) {
    private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");

    public EventReconciliationCommand {
        Objects.requireNonNull(operationId, "operationId must not be null");
        if (operationVersion <= 0) throw new IllegalArgumentException("operationVersion must be positive");
        Objects.requireNonNull(kind, "kind must not be null");
        reasonCode = required(reasonCode, "reasonCode", 100);
        policyVersion = required(policyVersion, "policyVersion", 150);
        moves = List.copyOf(Objects.requireNonNull(moves, "moves must not be null"));
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(causationId, "causationId must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        validateMoves(kind, moves);
        if (operationFingerprint == null
                || !SHA256.matcher(operationFingerprint).matches()
                || !fingerprint(kind, reasonCode, policyVersion, moves).equals(operationFingerprint)) {
            throw new IllegalArgumentException("operationFingerprint does not match reconciliation material");
        }
    }

    public static EventReconciliationCommand capture(
            UUID operationId,
            long operationVersion,
            Kind kind,
            String reasonCode,
            String policyVersion,
            List<Move> moves,
            UUID correlationId,
            UUID causationId,
            Instant createdAt) {
        return new EventReconciliationCommand(
                operationId,
                operationVersion,
                kind,
                reasonCode,
                policyVersion,
                fingerprint(kind, reasonCode, policyVersion, moves),
                moves,
                correlationId,
                causationId,
                createdAt);
    }

    public static String fingerprint(Kind kind, String reasonCode, String policyVersion, List<Move> moves) {
        var canonicalMoves = moves.stream()
                .map(move ->
                        move.position() + ":" + move.mentionId() + ":" + move.fromEventId() + ":" + move.toEventId())
                .collect(Collectors.joining("|"));
        return sha256(String.join(
                "|",
                "event-reconciliation-v1",
                kind.name(),
                reasonCode.strip(),
                policyVersion.strip(),
                canonicalMoves));
    }

    private static void validateMoves(Kind kind, List<Move> moves) {
        if (moves.isEmpty()) throw new IllegalArgumentException("reconciliation must contain moves");
        var mentions = new HashSet<UUID>();
        for (int index = 0; index < moves.size(); index++) {
            var move = moves.get(index);
            if (move.position() != index + 1) throw new IllegalArgumentException("move positions must be contiguous");
            if (!mentions.add(move.mentionId())) throw new IllegalArgumentException("mention may move only once");
        }
        if (kind == Kind.MERGE && moves.stream().map(Move::toEventId).distinct().count() != 1) {
            throw new IllegalArgumentException("MERGE moves must share one target Event");
        }
        if (kind == Kind.SPLIT
                && (moves.stream().map(Move::fromEventId).distinct().count() != 1
                        || moves.stream().map(Move::toEventId).distinct().count() < 2)) {
            throw new IllegalArgumentException("SPLIT moves must divide one source into multiple Events");
        }
    }

    public enum Kind {
        MERGE,
        SPLIT
    }

    public record Move(int position, UUID mentionId, UUID fromEventId, UUID toEventId) {
        public Move {
            if (position <= 0) throw new IllegalArgumentException("position must be positive");
            Objects.requireNonNull(mentionId);
            Objects.requireNonNull(fromEventId);
            Objects.requireNonNull(toEventId);
            if (fromEventId.equals(toEventId)) throw new IllegalArgumentException("move endpoints must differ");
        }
    }

    private static String required(String value, String name, int max) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        var normalized = value.strip();
        if (normalized.length() > max) throw new IllegalArgumentException(name + " is too long");
        return normalized;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
