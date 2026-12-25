package dev.vlfors.chainnews.graph.internal.application.projection;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** Hashes the projection's canonical ID-ordered lines without retaining earlier pages. */
public final class ProjectionFingerprint {
    private final MessageDigest digest = sha256();
    private String previousLine;

    public void appendPage(List<String> lines) {
        lines.stream().sorted().forEach(this::append);
    }

    public void append(String line) {
        if (previousLine != null && previousLine.compareTo(line) > 0) {
            throw new GraphProjectionContractException("graph fingerprint rows are out of ID order");
        }
        digest.update((line + "\n").getBytes(StandardCharsets.UTF_8));
        previousLine = line;
    }

    public String finish() {
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
