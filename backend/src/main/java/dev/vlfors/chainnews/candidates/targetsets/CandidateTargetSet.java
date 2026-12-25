package dev.vlfors.chainnews.candidates.targetsets;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Authoritative manifest of one target run: the complete selected set, rank and
 * run-specific versions. Published as {@value #EVENT_TYPE} and returned unchanged by the
 * paged active-target-set export. {@code targetGeneration} is the only order of manifests
 * of one target.
 */
public record CandidateTargetSet(
        UUID messageId,
        UUID runId,
        long targetGeneration,
        long dirtyRevision,
        UUID targetEventId,
        long targetEventFactsVersion,
        long targetMembershipVersion,
        long targetSnapshotVersion,
        String searchVersion,
        long configGeneration,
        String configFingerprint,
        List<CandidateTargetSetPair> pairs,
        int selectedCount,
        String selectedSetFingerprint,
        UUID correlationId,
        UUID causationId,
        int schemaVersion) {
    public static final String EVENT_TYPE = "causal-candidate.target-selection-completed";
    public static final String TOPIC = "causal-candidate.target-selection-completed.v1";
    public static final int CURRENT_SCHEMA_VERSION = 1;

    public CandidateTargetSet {
        Objects.requireNonNull(runId, "runId must not be null");
        Objects.requireNonNull(targetEventId, "targetEventId must not be null");
        if (targetGeneration <= 0 || targetEventFactsVersion <= 0 || targetMembershipVersion < 0) {
            throw new IllegalArgumentException("invalid target-set versions");
        }
        Objects.requireNonNull(searchVersion, "searchVersion must not be null");
        Objects.requireNonNull(configFingerprint, "configFingerprint must not be null");
        pairs = List.copyOf(Objects.requireNonNull(pairs, "pairs must not be null")).stream()
                .sorted(Comparator.comparingInt(CandidateTargetSetPair::rank)
                        .thenComparing(it -> it.sourceEventId().toString()))
                .toList();
        if (selectedCount != pairs.size()) throw new IllegalArgumentException("selectedCount must match pairs");
        var expected = selectedSetFingerprint(targetEventFactsVersion, targetMembershipVersion, pairs);
        if (!expected.equals(selectedSetFingerprint)) {
            throw new IllegalArgumentException("selectedSetFingerprint does not match pairs");
        }
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(causationId, "causationId must not be null");
        if (schemaVersion != CURRENT_SCHEMA_VERSION) throw new IllegalArgumentException("unsupported schemaVersion");
    }

    /**
     * SHA-256 of the rank-ordered {@code (rank, source, evaluation, source facts/membership versions)}
     * list with the target facts/membership versions. Candidate, lifecycle and run identity are
     * excluded, so runs with the same composition and context share the fingerprint.
     */
    public static String selectedSetFingerprint(
            long targetFactsVersion, long targetMembershipVersion, List<CandidateTargetSetPair> pairs) {
        var canonical = "selected-set-v1|" + targetFactsVersion + "|" + targetMembershipVersion + "|"
                + pairs.stream()
                        .sorted(Comparator.comparingInt(CandidateTargetSetPair::rank)
                                .thenComparing(it -> it.sourceEventId().toString()))
                        .map(it -> it.rank() + ":" + it.sourceEventId() + ":" + it.evaluationFingerprint() + ":"
                                + it.sourceEventFactsVersion() + ":" + it.sourceMembershipVersion())
                        .collect(Collectors.joining(","));
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /**
     * Material identity of one pair in this manifest. Ranking, quota, run/message identity and score components are
     * deliberately excluded: they are audit data and must not trigger a paid replay. Facts, membership, snapshots,
     * candidate lifecycle, discovery kind and policy/config versions are included.
     */
    public String materialFingerprint(CandidateTargetSetPair pair) {
        var channels = pair.channels().stream()
                .map(channel -> channel.channel() + ":" + channel.channelVersion())
                .sorted()
                .collect(Collectors.joining(","));
        var canonical = String.join(
                "|",
                "candidate-material-v1",
                targetEventId.toString(),
                Long.toString(targetEventFactsVersion),
                Long.toString(targetMembershipVersion),
                Long.toString(targetSnapshotVersion),
                searchVersion,
                Long.toString(configGeneration),
                configFingerprint,
                pair.sourceEventId().toString(),
                Long.toString(pair.lifecycleVersion()),
                Long.toString(pair.sourceEventFactsVersion()),
                Long.toString(pair.sourceMembershipVersion()),
                Long.toString(pair.sourceSnapshotVersion()),
                pair.sourceFactsFingerprint(),
                pair.origin(),
                channels);
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
