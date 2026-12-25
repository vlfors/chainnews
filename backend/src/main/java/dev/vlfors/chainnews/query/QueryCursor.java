package dev.vlfors.chainnews.query;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

final class QueryCursor {
    private static final byte VERSION = 1;
    private static final int DIGEST_SIZE = 32;
    private static final int PAYLOAD_SIZE = 1 + 8 + 8 + 4 + 16 + DIGEST_SIZE;
    private static final Duration LIFETIME = Duration.ofMinutes(15);
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final byte[] activeKey;
    private final byte[] previousKey;
    private final Clock clock;

    QueryCursor(String activeSecret, String previousSecret, Clock clock) {
        activeKey = keyBytes(activeSecret);
        previousKey = previousSecret.isEmpty() ? null : keyBytes(previousSecret);
        this.clock = clock;
    }

    State open(String token, String scope) {
        if (token == null) {
            return new State(null, clock.instant().plus(LIFETIME).getEpochSecond());
        }
        if (token.length() > 512) {
            throw invalid();
        }

        String[] parts = token.split("\\.", -1);
        if (parts.length != 2) {
            throw invalid();
        }
        byte[] payload = decode(parts[0]);
        byte[] signature = decode(parts[1]);
        if (payload.length != PAYLOAD_SIZE || signature.length != DIGEST_SIZE) {
            throw invalid();
        }
        byte[] key = verificationKey(payload, signature);
        ByteBuffer data = ByteBuffer.wrap(payload);
        byte version = data.get();
        long expiresAt = data.getLong();
        long seconds = data.getLong();
        int nanos = data.getInt();
        UUID id = new UUID(data.getLong(), data.getLong());
        byte[] scopeDigest = new byte[DIGEST_SIZE];
        data.get(scopeDigest);
        if (version != VERSION
                || expiresAt <= clock.instant().getEpochSecond()
                || !MessageDigest.isEqual(scopeDigest, scopeDigest(key, scope))) {
            throw invalid();
        }
        return new State(new Position(Instant.ofEpochSecond(seconds, nanos), id), expiresAt);
    }

    String next(State state, String scope, Position position) {
        UUID id = position.id();
        Instant time = position.time();
        byte[] payload = ByteBuffer.allocate(PAYLOAD_SIZE)
                .put(VERSION)
                .putLong(state.expiresAt())
                .putLong(time.getEpochSecond())
                .putInt(time.getNano())
                .putLong(id.getMostSignificantBits())
                .putLong(id.getLeastSignificantBits())
                .put(scopeDigest(activeKey, scope))
                .array();
        return ENCODER.encodeToString(payload) + "." + ENCODER.encodeToString(mac(activeKey, (byte) 1, payload));
    }

    private byte[] verificationKey(byte[] payload, byte[] signature) {
        if (MessageDigest.isEqual(mac(activeKey, (byte) 1, payload), signature)) {
            return activeKey;
        }
        if (previousKey != null && MessageDigest.isEqual(mac(previousKey, (byte) 1, payload), signature)) {
            return previousKey;
        }
        throw invalid();
    }

    private static byte[] scopeDigest(byte[] key, String scope) {
        return mac(key, (byte) 2, scope.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] mac(byte[] key, byte purpose, byte[] value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            mac.update(purpose);
            return mac.doFinal(value);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Cannot sign query cursor", exception);
        }
    }

    private static byte[] keyBytes(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) {
            throw new IllegalArgumentException("Query cursor secrets must have at least 32 bytes");
        }
        return bytes;
    }

    private static byte[] decode(String value) {
        try {
            byte[] bytes = DECODER.decode(value);
            if (!ENCODER.encodeToString(bytes).equals(value)) {
                throw invalid();
            }
            return bytes;
        } catch (IllegalArgumentException exception) {
            throw invalid();
        }
    }

    private static QueryFailure invalid() {
        return new QueryFailure(QueryFailure.Code.INVALID_CURSOR);
    }

    record Position(Instant time, UUID id) {}

    record State(Position after, long expiresAt) {}
}
