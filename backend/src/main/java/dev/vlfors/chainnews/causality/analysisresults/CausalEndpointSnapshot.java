package dev.vlfors.chainnews.causality.analysisresults;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Immutable open-world endpoint input. A technical promotion from a mention to an Event does not change material
 * identity when {@code bindingMeaningFingerprint} and the captured semantic input stay equal.
 */
public record CausalEndpointSnapshot(
        int contractVersion,
        UUID endpointId,
        Kind kind,
        List<UUID> mentionIds,
        UUID eventId,
        long sourceRevision,
        String sourceContentFingerprint,
        String bindingMeaningFingerprint,
        String rawPredicate,
        String statement,
        String modality,
        List<Participant> participants,
        Time time,
        List<Evidence> evidence,
        List<MaterialVersion> materialVersions,
        String materialFingerprint) {
    public static final int CONTRACT_VERSION = 1;
    private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");

    public CausalEndpointSnapshot {
        if (contractVersion != CONTRACT_VERSION) throw new IllegalArgumentException("unsupported endpoint contract");
        Objects.requireNonNull(endpointId, "endpointId must not be null");
        Objects.requireNonNull(kind, "kind must not be null");
        mentionIds = List.copyOf(Objects.requireNonNull(mentionIds, "mentionIds must not be null"));
        if (mentionIds.isEmpty()) throw new IllegalArgumentException("mentionIds must not be empty");
        if (kind == Kind.MENTION && eventId != null) {
            throw new IllegalArgumentException("a MENTION endpoint cannot declare an Event binding");
        }
        if (kind == Kind.EVENT && eventId == null) {
            throw new IllegalArgumentException("an EVENT endpoint requires eventId");
        }
        if (sourceRevision <= 0) throw new IllegalArgumentException("sourceRevision must be positive");
        requireFingerprint(sourceContentFingerprint, "sourceContentFingerprint");
        requireFingerprint(bindingMeaningFingerprint, "bindingMeaningFingerprint");
        rawPredicate = requireText(rawPredicate, "rawPredicate");
        statement = requireText(statement, "statement");
        modality = requireText(modality, "modality");
        participants = List.copyOf(Objects.requireNonNull(participants, "participants must not be null"));
        Objects.requireNonNull(time, "time must not be null");
        evidence = List.copyOf(Objects.requireNonNull(evidence, "evidence must not be null"));
        if (evidence.isEmpty()) throw new IllegalArgumentException("evidence must not be empty");
        materialVersions = List.copyOf(Objects.requireNonNull(materialVersions, "materialVersions must not be null"));
        var expected = fingerprint(
                sourceContentFingerprint,
                bindingMeaningFingerprint,
                rawPredicate,
                statement,
                modality,
                participants,
                time,
                evidence,
                materialVersions);
        if (!expected.equals(materialFingerprint)) {
            throw new IllegalArgumentException("materialFingerprint does not match endpoint input");
        }
    }

    public static CausalEndpointSnapshot capture(
            UUID endpointId,
            Kind kind,
            List<UUID> mentionIds,
            UUID eventId,
            long sourceRevision,
            String sourceContentFingerprint,
            String bindingMeaningFingerprint,
            String rawPredicate,
            String statement,
            String modality,
            List<Participant> participants,
            Time time,
            List<Evidence> evidence,
            List<MaterialVersion> materialVersions) {
        var fingerprint = fingerprint(
                sourceContentFingerprint,
                bindingMeaningFingerprint,
                rawPredicate,
                statement,
                modality,
                participants,
                time,
                evidence,
                materialVersions);
        return new CausalEndpointSnapshot(
                CONTRACT_VERSION,
                endpointId,
                kind,
                mentionIds,
                eventId,
                sourceRevision,
                sourceContentFingerprint,
                bindingMeaningFingerprint,
                rawPredicate,
                statement,
                modality,
                participants,
                time,
                evidence,
                materialVersions,
                fingerprint);
    }

    /**
     * Identity of this captured representation. Unlike {@link #materialFingerprint()}, it changes on a purely
     * technical MENTION-to-EVENT promotion so both immutable snapshots remain auditable.
     */
    public String snapshotFingerprint() {
        var mentions = mentionIds.stream().map(UUID::toString).sorted().toList();
        return sha256(canonical(List.of(
                "causal-endpoint-snapshot-v1",
                endpointId.toString(),
                kind.name(),
                canonical(mentions),
                value(eventId),
                Long.toString(sourceRevision),
                materialFingerprint)));
    }

    private static String fingerprint(
            String sourceContentFingerprint,
            String bindingMeaningFingerprint,
            String rawPredicate,
            String statement,
            String modality,
            List<Participant> participants,
            Time time,
            List<Evidence> evidence,
            List<MaterialVersion> materialVersions) {
        requireFingerprint(sourceContentFingerprint, "sourceContentFingerprint");
        requireFingerprint(bindingMeaningFingerprint, "bindingMeaningFingerprint");
        var participantInput =
                participants.stream().map(Participant::canonical).sorted().toList();
        var evidenceInput = evidence.stream().map(Evidence::canonical).sorted().toList();
        var versionInput = materialVersions.stream()
                .map(MaterialVersion::materialCanonical)
                .sorted()
                .toList();
        return sha256(canonical(List.of(
                "causal-endpoint-material-v1",
                sourceContentFingerprint,
                bindingMeaningFingerprint,
                rawPredicate,
                statement,
                modality,
                canonical(participantInput),
                time.canonical(),
                canonical(evidenceInput),
                canonical(versionInput))));
    }

    private static String canonical(List<String> values) {
        var result = new StringBuilder();
        for (var value : values) result.append(value.length()).append(':').append(value);
        return result.toString();
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.strip();
    }

    private static String requireFingerprint(String value, String name) {
        if (value == null || !SHA256.matcher(value).matches()) {
            throw new IllegalArgumentException(name + " must be a SHA-256 fingerprint");
        }
        return value;
    }

    public enum Kind {
        MENTION,
        EVENT
    }

    /** Resolution IDs/states are audit data; semanticFingerprint represents the meaning actually used by analysis. */
    public record Participant(
            String rawRole, String literal, UUID resolvedEntityId, String resolutionState, String semanticFingerprint) {
        public Participant {
            rawRole = requireText(rawRole, "rawRole");
            literal = requireText(literal, "literal");
            resolutionState = requireText(resolutionState, "resolutionState");
            requireFingerprint(semanticFingerprint, "semanticFingerprint");
        }

        String canonical() {
            return CausalEndpointSnapshot.canonical(List.of(rawRole, literal, semanticFingerprint));
        }
    }

    public record Time(
            String expression, Instant start, Instant endExclusive, String granularity, String semanticFingerprint) {
        public Time {
            granularity = requireText(granularity, "granularity");
            requireFingerprint(semanticFingerprint, "time.semanticFingerprint");
            if (start != null && endExclusive != null && endExclusive.isBefore(start)) {
                throw new IllegalArgumentException("time end precedes start");
            }
        }

        String canonical() {
            return CausalEndpointSnapshot.canonical(
                    List.of(value(expression), value(start), value(endExclusive), granularity, semanticFingerprint));
        }
    }

    public record Evidence(UUID articleId, String segmentId, String quote, String provenanceFingerprint) {
        public Evidence {
            Objects.requireNonNull(articleId, "articleId must not be null");
            segmentId = requireText(segmentId, "segmentId");
            quote = requireText(quote, "quote");
            requireFingerprint(provenanceFingerprint, "provenanceFingerprint");
        }

        String canonical() {
            return CausalEndpointSnapshot.canonical(
                    List.of(articleId.toString(), segmentId, quote, provenanceFingerprint));
        }
    }

    /** Numeric versions are audit lineage; the corresponding fingerprint is the material input. */
    public record MaterialVersion(String name, long version, String fingerprint) {
        public MaterialVersion {
            name = requireText(name, "material version name");
            if (version < 0) throw new IllegalArgumentException("material version must not be negative");
            requireFingerprint(fingerprint, "material version fingerprint");
        }

        String materialCanonical() {
            return CausalEndpointSnapshot.canonical(List.of(name, fingerprint));
        }
    }

    private static String value(Object value) {
        return value == null ? "-" : value.toString();
    }
}
