package dev.vlfors.chainnews.causality.internal.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** SHA-256 hex fingerprint of a canonical serialization. */
public final class CausalFingerprint {
    private static final Pattern HEX = Pattern.compile("^[0-9a-f]{64}$");

    private CausalFingerprint() {}

    public static String sha256(String canonical) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static String require(String value, String name) {
        if (value == null || !HEX.matcher(value).matches()) {
            throw new IllegalArgumentException(name + " must be a SHA-256 hex fingerprint");
        }
        return value;
    }
}
