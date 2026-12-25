package dev.vlfors.chainnews.causality.analysisresults;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/** The exact proposition assessed. SUPPORTED applies to every field, not to a different positive proposition. */
public record CausalPropositionSnapshot(
        int contractVersion,
        Operator operator,
        Polarity polarity,
        Modality modality,
        List<String> conditions,
        String content,
        String materialFingerprint) {
    public static final int CONTRACT_VERSION = 1;

    public CausalPropositionSnapshot {
        if (contractVersion != CONTRACT_VERSION) throw new IllegalArgumentException("unsupported proposition contract");
        Objects.requireNonNull(operator, "operator must not be null");
        Objects.requireNonNull(polarity, "polarity must not be null");
        Objects.requireNonNull(modality, "modality must not be null");
        conditions = List.copyOf(Objects.requireNonNull(conditions, "conditions must not be null")).stream()
                .map(CausalPropositionSnapshot::text)
                .sorted()
                .toList();
        content = text(content);
        var expected = fingerprint(operator, polarity, modality, conditions, content);
        if (!expected.equals(materialFingerprint)) {
            throw new IllegalArgumentException("materialFingerprint does not match proposition");
        }
    }

    public static CausalPropositionSnapshot capture(
            Operator operator, Polarity polarity, Modality modality, List<String> conditions, String content) {
        var normalized = List.copyOf(conditions).stream()
                .map(CausalPropositionSnapshot::text)
                .sorted()
                .toList();
        var bounded = text(content);
        if (bounded.length() > 2_000) throw new IllegalArgumentException("proposition content exceeds 2000 chars");
        return new CausalPropositionSnapshot(
                CONTRACT_VERSION,
                operator,
                polarity,
                modality,
                normalized,
                bounded,
                fingerprint(operator, polarity, modality, normalized, bounded));
    }

    private static String fingerprint(
            Operator operator, Polarity polarity, Modality modality, List<String> conditions, String content) {
        return sha256(String.join(
                "|",
                "causal-proposition-material-v1",
                operator.name(),
                polarity.name(),
                modality.name(),
                String.join("\u001f", conditions),
                content));
    }

    private static String text(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("text must not be blank");
        return value.strip().replaceAll("\\s+", " ");
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public enum Operator {
        CAUSES,
        CONTRIBUTES_TO
    }

    public enum Polarity {
        POSITIVE,
        DENIED
    }

    public enum Modality {
        OCCURRED,
        ONGOING,
        POSSIBLE,
        PLANNED,
        CONDITIONAL
    }
}
