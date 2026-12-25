package dev.vlfors.chainnews.validation.acceptedrelations;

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

/**
 * Immutable, explicitly observed or hypothesized causal path. A path is not an accepted end-to-end relation:
 * {@code endToEndRelationId} is present only when that exact proposition was assessed independently.
 */
public record MediatedCausalPath(
        UUID pathId,
        long pathVersion,
        UUID sourceEventId,
        UUID targetEventId,
        Mediation mediation,
        Status status,
        UUID endToEndRelationId,
        Long endToEndRelationVersion,
        String materialFingerprint,
        List<Step> steps,
        Instant recordedAt) {
    public static final String SOURCE = "SOURCE";
    public static final String TARGET = "TARGET";
    private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");

    public MediatedCausalPath {
        Objects.requireNonNull(pathId, "pathId must not be null");
        Objects.requireNonNull(sourceEventId, "sourceEventId must not be null");
        Objects.requireNonNull(targetEventId, "targetEventId must not be null");
        Objects.requireNonNull(mediation, "mediation must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(recordedAt, "recordedAt must not be null");
        if (sourceEventId.equals(targetEventId)) throw new IllegalArgumentException("source equals target");
        if (pathVersion <= 0) throw new IllegalArgumentException("pathVersion must be positive");
        if ((endToEndRelationId == null) != (endToEndRelationVersion == null)
                || endToEndRelationVersion != null && endToEndRelationVersion <= 0) {
            throw new IllegalArgumentException("end-to-end relation id and positive version must be supplied together");
        }
        steps = List.copyOf(Objects.requireNonNull(steps, "steps must not be null"));
        validateTopology(steps, mediation);
        var expected = fingerprint(
                sourceEventId, targetEventId, mediation, endToEndRelationId, endToEndRelationVersion, steps);
        if (!SHA256.matcher(Objects.requireNonNull(materialFingerprint, "materialFingerprint must not be null"))
                        .matches()
                || !expected.equals(materialFingerprint)) {
            throw new IllegalArgumentException("materialFingerprint does not match path material");
        }
    }

    public static MediatedCausalPath capture(
            UUID pathId,
            long pathVersion,
            UUID sourceEventId,
            UUID targetEventId,
            Mediation mediation,
            Status status,
            List<Step> steps,
            Instant recordedAt) {
        return capture(
                pathId, pathVersion, sourceEventId, targetEventId, mediation, status, null, null, steps, recordedAt);
    }

    public static MediatedCausalPath capture(
            UUID pathId,
            long pathVersion,
            UUID sourceEventId,
            UUID targetEventId,
            Mediation mediation,
            Status status,
            UUID endToEndRelationId,
            Long endToEndRelationVersion,
            List<Step> steps,
            Instant recordedAt) {
        return new MediatedCausalPath(
                pathId,
                pathVersion,
                sourceEventId,
                targetEventId,
                mediation,
                status,
                endToEndRelationId,
                endToEndRelationVersion,
                fingerprint(
                        sourceEventId, targetEventId, mediation, endToEndRelationId, endToEndRelationVersion, steps),
                steps,
                recordedAt);
    }

    public static String fingerprint(
            UUID sourceEventId,
            UUID targetEventId,
            Mediation mediation,
            UUID endToEndRelationId,
            Long endToEndRelationVersion,
            List<Step> steps) {
        var canonicalSteps = steps.stream()
                .map(step -> String.join(
                        ":",
                        Integer.toString(step.position()),
                        step.causeRef(),
                        step.effectRef(),
                        step.proposition().materialFingerprint(),
                        step.basis().name(),
                        String.join(",", step.evidenceIds().stream().sorted().toList())))
                .collect(Collectors.joining("|"));
        return sha256(String.join(
                "|",
                "mediated-causal-path-v1",
                sourceEventId.toString(),
                targetEventId.toString(),
                mediation.name(),
                endToEndRelationId == null ? "-" : endToEndRelationId.toString(),
                endToEndRelationVersion == null ? "-" : endToEndRelationVersion.toString(),
                canonicalSteps));
    }

    private static void validateTopology(List<Step> steps, Mediation mediation) {
        if (steps.isEmpty()) throw new IllegalArgumentException("path must contain a mechanism step");
        if (mediation == Mediation.DIRECT && steps.size() != 1) {
            throw new IllegalArgumentException("DIRECT path must contain exactly one step");
        }
        if (mediation == Mediation.MEDIATED && steps.size() < 2) {
            throw new IllegalArgumentException("MEDIATED path must contain at least two steps");
        }
        if (!SOURCE.equals(steps.getFirst().causeRef())
                || !TARGET.equals(steps.getLast().effectRef())) {
            throw new IllegalArgumentException("path endpoints must be SOURCE and TARGET");
        }
        var intermediates = new HashSet<String>();
        for (int index = 0; index < steps.size(); index++) {
            var step = steps.get(index);
            if (step.position() != index + 1) throw new IllegalArgumentException("step positions must be contiguous");
            if (index > 0 && !steps.get(index - 1).effectRef().equals(step.causeRef())) {
                throw new IllegalArgumentException("mechanism path is broken");
            }
            if (index < steps.size() - 1) {
                var intermediate = step.effectRef();
                if (SOURCE.equals(intermediate) || TARGET.equals(intermediate) || !intermediates.add(intermediate)) {
                    throw new IllegalArgumentException("mechanism path contains a cycle or invalid intermediate");
                }
            }
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public enum Mediation {
        DIRECT,
        MEDIATED,
        UNKNOWN
    }

    public enum Status {
        ACTIVE,
        REVOKED
    }

    public enum Basis {
        CASE_EVIDENCE,
        BACKGROUND_KNOWLEDGE,
        HYPOTHESIZED
    }

    public record Proposition(
            String operator, String polarity, String modality, String content, String materialFingerprint) {
        public Proposition {
            operator = required(operator, "operator");
            polarity = required(polarity, "polarity");
            modality = required(modality, "modality");
            content = required(content, "content");
            if (content.length() > 2_000) throw new IllegalArgumentException("proposition content is too long");
            if (!SHA256.matcher(Objects.requireNonNull(materialFingerprint)).matches()) {
                throw new IllegalArgumentException("proposition materialFingerprint must be SHA-256");
            }
        }

        public static Proposition capture(String operator, String polarity, String modality, String content) {
            var normalized = String.join(
                    "|",
                    required(operator, "operator"),
                    required(polarity, "polarity"),
                    required(modality, "modality"),
                    required(content, "content"));
            return new Proposition(operator, polarity, modality, content, sha256(normalized));
        }
    }

    public record Step(
            int position,
            String causeRef,
            String effectRef,
            Proposition proposition,
            List<String> evidenceIds,
            Basis basis) {
        public Step {
            if (position <= 0) throw new IllegalArgumentException("position must be positive");
            causeRef = required(causeRef, "causeRef");
            effectRef = required(effectRef, "effectRef");
            if (causeRef.equals(effectRef)) throw new IllegalArgumentException("step endpoints must differ");
            Objects.requireNonNull(proposition, "proposition must not be null");
            Objects.requireNonNull(basis, "basis must not be null");
            evidenceIds = List.copyOf(Objects.requireNonNull(evidenceIds, "evidenceIds must not be null"));
            if (evidenceIds.stream().anyMatch(value -> value == null || value.isBlank())) {
                throw new IllegalArgumentException("evidenceIds must be nonblank");
            }
            if (basis != Basis.HYPOTHESIZED && evidenceIds.isEmpty()) {
                throw new IllegalArgumentException("grounded mechanism basis requires evidenceIds");
            }
        }
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.strip();
    }
}
