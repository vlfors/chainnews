package dev.vlfors.chainnews.causality.analysisresults;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Versioned material hypothesis plus append-only discovery/source provenance. */
public record CausalHypothesisSnapshot(
        UUID hypothesisId,
        long hypothesisVersion,
        CausalEndpointSnapshot source,
        CausalEndpointSnapshot target,
        CausalPropositionSnapshot proposition,
        String initialOrigin,
        Set<String> discoveryChannels,
        Set<UUID> sourceClaimIds,
        String materialFingerprint) {
    public CausalHypothesisSnapshot {
        Objects.requireNonNull(hypothesisId, "hypothesisId must not be null");
        if (hypothesisVersion <= 0) throw new IllegalArgumentException("hypothesisVersion must be positive");
        Objects.requireNonNull(source, "source must not be null");
        Objects.requireNonNull(target, "target must not be null");
        Objects.requireNonNull(proposition, "proposition must not be null");
        if (source.endpointId().equals(target.endpointId())) throw new IllegalArgumentException("self endpoint pair");
        initialOrigin = requireText(initialOrigin);
        discoveryChannels = Set.copyOf(new TreeSet<>(Objects.requireNonNull(discoveryChannels)));
        sourceClaimIds = Set.copyOf(Objects.requireNonNull(sourceClaimIds));
        var expected = materialFingerprint(source, target, proposition);
        if (!expected.equals(materialFingerprint)) {
            throw new IllegalArgumentException("materialFingerprint does not match hypothesis");
        }
    }

    public static CausalHypothesisSnapshot capture(
            UUID hypothesisId,
            long hypothesisVersion,
            CausalEndpointSnapshot source,
            CausalEndpointSnapshot target,
            CausalPropositionSnapshot proposition,
            String initialOrigin,
            Set<String> discoveryChannels,
            Set<UUID> sourceClaimIds) {
        return new CausalHypothesisSnapshot(
                hypothesisId,
                hypothesisVersion,
                source,
                target,
                proposition,
                initialOrigin,
                discoveryChannels,
                sourceClaimIds,
                materialFingerprint(source, target, proposition));
    }

    /** Discovery rank, channel and technical endpoint IDs are deliberately absent from the paid-work key. */
    public String paidWorkKey() {
        return materialFingerprint;
    }

    public boolean selfCollapsed() {
        return source.eventId() != null && source.eventId().equals(target.eventId());
    }

    private static String materialFingerprint(
            CausalEndpointSnapshot source, CausalEndpointSnapshot target, CausalPropositionSnapshot proposition) {
        return sha256(String.join(
                "|",
                "causal-hypothesis-material-v1",
                source.materialFingerprint(),
                target.materialFingerprint(),
                proposition.materialFingerprint()));
    }

    private static String requireText(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("initialOrigin must not be blank");
        return value.strip();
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
