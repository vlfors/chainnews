package dev.vlfors.chainnews.causality.analysisresults;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/** Deterministic endpoint-aware validation; publication remains a separate decision. */
public record OpenAssessmentVerification(
        int contractVersion,
        String assessmentConclusion,
        boolean evidenceContractValid,
        boolean inputCurrent,
        boolean publishable,
        String publicationReason,
        List<String> reasonCodes,
        String fingerprint) {
    public static final int CONTRACT_VERSION = 1;

    public OpenAssessmentVerification {
        if (contractVersion != CONTRACT_VERSION)
            throw new IllegalArgumentException("unsupported verification contract");
        Objects.requireNonNull(assessmentConclusion);
        Objects.requireNonNull(publicationReason);
        reasonCodes = List.copyOf(Objects.requireNonNull(reasonCodes)).stream()
                .distinct()
                .sorted()
                .toList();
        var expected = fingerprint(
                assessmentConclusion, evidenceContractValid, inputCurrent, publishable, publicationReason, reasonCodes);
        if (!expected.equals(fingerprint)) throw new IllegalArgumentException("verification fingerprint mismatch");
    }

    public static OpenAssessmentVerification capture(
            String conclusion,
            boolean evidenceValid,
            boolean current,
            boolean publishable,
            String publicationReason,
            List<String> reasons) {
        var normalized = List.copyOf(reasons).stream().distinct().sorted().toList();
        return new OpenAssessmentVerification(
                CONTRACT_VERSION,
                conclusion,
                evidenceValid,
                current,
                publishable,
                publicationReason,
                normalized,
                fingerprint(conclusion, evidenceValid, current, publishable, publicationReason, normalized));
    }

    private static String fingerprint(
            String conclusion,
            boolean evidenceValid,
            boolean current,
            boolean publishable,
            String publicationReason,
            List<String> reasons) {
        var canonical = String.join(
                "|",
                "open-assessment-verification-v1",
                conclusion,
                Boolean.toString(evidenceValid),
                Boolean.toString(current),
                Boolean.toString(publishable),
                publicationReason,
                String.join(",", reasons));
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
