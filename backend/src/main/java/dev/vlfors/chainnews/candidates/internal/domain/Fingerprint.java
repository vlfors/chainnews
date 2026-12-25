package dev.vlfors.chainnews.candidates.internal.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

public record Fingerprint(String value) {
    public Fingerprint {
        Objects.requireNonNull(value, "value must not be null");
        value = value.strip().toLowerCase();
        if (!value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("fingerprint must be lowercase SHA-256 hex");
        }
    }

    public static Fingerprint sha256(String canonicalValue) {
        Objects.requireNonNull(canonicalValue, "canonicalValue must not be null");
        try {
            return new Fingerprint(HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256")
                            .digest(canonicalValue.getBytes(StandardCharsets.UTF_8))));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
