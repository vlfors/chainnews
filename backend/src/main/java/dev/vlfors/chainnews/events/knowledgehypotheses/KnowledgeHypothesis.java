package dev.vlfors.chainnews.events.knowledgehypotheses;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A model-suggested, non-evidentiary knowledge relation. It is deliberately separate from article
 * participants, canonical Event identity and causal evidence.
 */
public record KnowledgeHypothesis(
        UUID hypothesisId,
        long version,
        SubjectKind subjectKind,
        UUID subjectId,
        String subjectLabel,
        RelationType relationType,
        String proposedObjectLabel,
        UUID proposedObjectCandidateId,
        Origin origin,
        String modelId,
        String promptVersion,
        String inputFingerprint,
        String verificationHint,
        Status status,
        Verification verification,
        String materialFingerprint,
        Instant recordedAt) {
    private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");

    public KnowledgeHypothesis {
        Objects.requireNonNull(hypothesisId, "hypothesisId must not be null");
        if (version <= 0) throw new IllegalArgumentException("version must be positive");
        Objects.requireNonNull(subjectKind, "subjectKind must not be null");
        Objects.requireNonNull(subjectId, "subjectId must not be null");
        subjectLabel = required(subjectLabel, "subjectLabel", 500);
        Objects.requireNonNull(relationType, "relationType must not be null");
        proposedObjectLabel = required(proposedObjectLabel, "proposedObjectLabel", 500);
        Objects.requireNonNull(origin, "origin must not be null");
        modelId = required(modelId, "modelId", 200);
        promptVersion = required(promptVersion, "promptVersion", 200);
        requireSha256(inputFingerprint, "inputFingerprint");
        verificationHint = required(verificationHint, "verificationHint", 1_000);
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(recordedAt, "recordedAt must not be null");
        if (status.terminal() != (verification != null)) {
            throw new IllegalArgumentException("only terminal hypotheses carry verification provenance");
        }
        if (status == Status.VERIFIED && verification.matchedObjectLabel() == null) {
            throw new IllegalArgumentException("VERIFIED hypothesis requires a matched object");
        }
        var expected = fingerprint(
                subjectKind,
                subjectId,
                subjectLabel,
                relationType,
                proposedObjectLabel,
                proposedObjectCandidateId,
                origin,
                modelId,
                promptVersion,
                inputFingerprint,
                verificationHint);
        requireSha256(materialFingerprint, "materialFingerprint");
        if (!expected.equals(materialFingerprint)) {
            throw new IllegalArgumentException("materialFingerprint does not match proposal material");
        }
    }

    public static KnowledgeHypothesis proposed(
            UUID hypothesisId,
            SubjectKind subjectKind,
            UUID subjectId,
            String subjectLabel,
            RelationType relationType,
            String proposedObjectLabel,
            UUID proposedObjectCandidateId,
            Origin origin,
            String modelId,
            String promptVersion,
            String inputFingerprint,
            String verificationHint,
            Instant recordedAt) {
        return create(
                hypothesisId,
                1,
                subjectKind,
                subjectId,
                subjectLabel,
                relationType,
                proposedObjectLabel,
                proposedObjectCandidateId,
                origin,
                modelId,
                promptVersion,
                inputFingerprint,
                verificationHint,
                Status.PROPOSED,
                null,
                recordedAt);
    }

    public KnowledgeHypothesis queue(Instant at) {
        requireStatus(Status.PROPOSED);
        return copy(version + 1, Status.QUEUED, null, at);
    }

    public KnowledgeHypothesis resolve(Status outcome, Verification provenance, Instant at) {
        requireStatus(Status.QUEUED);
        if (!Objects.requireNonNull(outcome).terminal()) {
            throw new IllegalArgumentException("verification outcome must be terminal");
        }
        return copy(version + 1, outcome, Objects.requireNonNull(provenance), at);
    }

    /** A correction is a new proposal version; it cannot rewrite prior terminal verification history. */
    public KnowledgeHypothesis correct(
            String objectLabel,
            UUID objectCandidateId,
            String newInputFingerprint,
            String newVerificationHint,
            Instant at) {
        if (!status.terminal()) throw new IllegalStateException("only a terminal hypothesis can be corrected");
        var corrected = create(
                hypothesisId,
                version + 1,
                subjectKind,
                subjectId,
                subjectLabel,
                relationType,
                objectLabel,
                objectCandidateId,
                origin,
                modelId,
                promptVersion,
                newInputFingerprint,
                newVerificationHint,
                Status.PROPOSED,
                null,
                at);
        if (corrected.materialFingerprint.equals(materialFingerprint)) {
            throw new IllegalArgumentException("correction must change proposal material");
        }
        return corrected;
    }

    private KnowledgeHypothesis copy(long newVersion, Status newStatus, Verification newVerification, Instant at) {
        return new KnowledgeHypothesis(
                hypothesisId,
                newVersion,
                subjectKind,
                subjectId,
                subjectLabel,
                relationType,
                proposedObjectLabel,
                proposedObjectCandidateId,
                origin,
                modelId,
                promptVersion,
                inputFingerprint,
                verificationHint,
                newStatus,
                newVerification,
                materialFingerprint,
                at);
    }

    private void requireStatus(Status expected) {
        if (status != expected) throw new IllegalStateException("expected " + expected + " but was " + status);
    }

    private static KnowledgeHypothesis create(
            UUID hypothesisId,
            long version,
            SubjectKind subjectKind,
            UUID subjectId,
            String subjectLabel,
            RelationType relationType,
            String proposedObjectLabel,
            UUID proposedObjectCandidateId,
            Origin origin,
            String modelId,
            String promptVersion,
            String inputFingerprint,
            String verificationHint,
            Status status,
            Verification verification,
            Instant recordedAt) {
        return new KnowledgeHypothesis(
                hypothesisId,
                version,
                subjectKind,
                subjectId,
                subjectLabel,
                relationType,
                proposedObjectLabel,
                proposedObjectCandidateId,
                origin,
                modelId,
                promptVersion,
                inputFingerprint,
                verificationHint,
                status,
                verification,
                fingerprint(
                        subjectKind,
                        subjectId,
                        subjectLabel,
                        relationType,
                        proposedObjectLabel,
                        proposedObjectCandidateId,
                        origin,
                        modelId,
                        promptVersion,
                        inputFingerprint,
                        verificationHint),
                recordedAt);
    }

    public static String fingerprint(
            SubjectKind subjectKind,
            UUID subjectId,
            String subjectLabel,
            RelationType relationType,
            String objectLabel,
            UUID objectCandidateId,
            Origin origin,
            String modelId,
            String promptVersion,
            String inputFingerprint,
            String verificationHint) {
        return sha256(String.join(
                "|",
                "knowledge-hypothesis-v1",
                subjectKind.name(),
                subjectId.toString(),
                normalize(subjectLabel),
                relationType.name(),
                normalize(objectLabel),
                objectCandidateId == null ? "-" : objectCandidateId.toString(),
                origin.name(),
                modelId.strip(),
                promptVersion.strip(),
                inputFingerprint,
                verificationHint.strip()));
    }

    public enum SubjectKind {
        MENTION,
        ENTITY
    }

    public enum RelationType {
        LOCATED_IN,
        NEAR,
        OPERATED_BY,
        OWNED_BY,
        SERVES_REGION
    }

    public enum Origin {
        MODEL_SUGGESTED,
        IMPORTED,
        OPERATOR
    }

    public enum Status {
        PROPOSED,
        QUEUED,
        VERIFIED,
        REFUTED,
        AMBIGUOUS,
        NOT_FOUND;

        public boolean terminal() {
            return this == VERIFIED || this == REFUTED || this == AMBIGUOUS || this == NOT_FOUND;
        }
    }

    /** Authoritative retrieval/catalog provenance. Model rationale is intentionally not represented. */
    public record Verification(
            String sourceType,
            String sourceId,
            String sourceUri,
            String contentFingerprint,
            Instant observedAt,
            Instant validFrom,
            Instant validUntil,
            String matchedObjectLabel,
            UUID matchedObjectCandidateId) {
        public Verification {
            sourceType = required(sourceType, "sourceType", 100);
            sourceId = required(sourceId, "sourceId", 500);
            sourceUri = optional(sourceUri, 2_000);
            requireSha256(contentFingerprint, "contentFingerprint");
            Objects.requireNonNull(observedAt, "observedAt must not be null");
            if (validFrom != null && validUntil != null && validUntil.isBefore(validFrom)) {
                throw new IllegalArgumentException("validUntil precedes validFrom");
            }
            matchedObjectLabel = optional(matchedObjectLabel, 500);
            if (matchedObjectCandidateId != null && matchedObjectLabel == null) {
                throw new IllegalArgumentException("matched candidate requires a matched object label");
            }
        }
    }

    private static String required(String value, String name, int maxLength) {
        var normalized = optional(value, maxLength);
        if (normalized == null) throw new IllegalArgumentException(name + " must not be blank");
        return normalized;
    }

    private static String optional(String value, int maxLength) {
        if (value == null) return null;
        var normalized = value.strip();
        if (normalized.isEmpty()) return null;
        if (normalized.length() > maxLength) throw new IllegalArgumentException("value is too long");
        return normalized;
    }

    private static String normalize(String value) {
        return required(value, "value", 500).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static void requireSha256(String value, String name) {
        if (value == null || !SHA256.matcher(value).matches()) {
            throw new IllegalArgumentException(name + " must be a lowercase SHA-256");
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
}
