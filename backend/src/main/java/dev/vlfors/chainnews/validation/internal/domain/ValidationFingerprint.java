package dev.vlfors.chainnews.validation.internal.domain;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;

/** SHA-256 fingerprints and name-based UUIDv5 identities of canonical serializations. */
public final class ValidationFingerprint {
    private static final Pattern HEX = Pattern.compile("^[0-9a-f]{64}$");

    private ValidationFingerprint() {}

    public static String sha256(String canonical) {
        return HexFormat.of().formatHex(digest("SHA-256", canonical.getBytes(StandardCharsets.UTF_8)));
    }

    public static boolean valid(String value) {
        return value != null && HEX.matcher(value).matches();
    }

    public static String require(String value, String name) {
        if (!valid(value)) throw new IllegalArgumentException(name + " must be a SHA-256 hex fingerprint");
        return value;
    }

    public static UUID uuidV5(UUID namespace, String name) {
        var input = ByteBuffer.allocate(16 + name.getBytes(StandardCharsets.UTF_8).length)
                .putLong(namespace.getMostSignificantBits())
                .putLong(namespace.getLeastSignificantBits())
                .put(name.getBytes(StandardCharsets.UTF_8))
                .array();
        var hash = digest("SHA-1", input);
        hash[6] = (byte) ((hash[6] & 0x0f) | 0x50);
        hash[8] = (byte) ((hash[8] & 0x3f) | 0x80);
        var buffer = ByteBuffer.wrap(hash, 0, 16);
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    private static byte[] digest(String algorithm, byte[] input) {
        try {
            return MessageDigest.getInstance(algorithm).digest(input);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
