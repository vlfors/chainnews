package dev.vlfors.chainnews.validation.internal.domain;

import java.util.Objects;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * One pre-assessment discovery of a hypothesis by a candidate evaluation in a target run. It is
 * retrieval history: it never changes the hypothesis identity or relation lifecycle.
 */
public record CandidateDiscovery(
        UUID candidateId,
        long candidateLifecycleVersion,
        String evaluationFingerprint,
        UUID runId,
        long targetGeneration,
        String origin,
        List<DiscoveryChannel> channels,
        String materialFingerprint) {
    public CandidateDiscovery(
            UUID candidateId,
            long candidateLifecycleVersion,
            String evaluationFingerprint,
            UUID runId,
            long targetGeneration) {
        this(
                candidateId,
                candidateLifecycleVersion,
                evaluationFingerprint,
                runId,
                targetGeneration,
                "SEARCH",
                List.of(),
                evaluationFingerprint);
    }

    public CandidateDiscovery(
            UUID candidateId,
            long candidateLifecycleVersion,
            String evaluationFingerprint,
            UUID runId,
            long targetGeneration,
            String origin) {
        this(
                candidateId,
                candidateLifecycleVersion,
                evaluationFingerprint,
                runId,
                targetGeneration,
                origin,
                List.of(),
                evaluationFingerprint);
    }

    public CandidateDiscovery(
            UUID candidateId,
            long candidateLifecycleVersion,
            String evaluationFingerprint,
            UUID runId,
            long targetGeneration,
            String origin,
            List<DiscoveryChannel> channels) {
        this(
                candidateId,
                candidateLifecycleVersion,
                evaluationFingerprint,
                runId,
                targetGeneration,
                origin,
                channels,
                evaluationFingerprint);
    }

    public CandidateDiscovery {
        Objects.requireNonNull(candidateId, "candidateId must not be null");
        ValidationFingerprint.require(evaluationFingerprint, "evaluationFingerprint");
        Objects.requireNonNull(runId, "runId must not be null");
        if (candidateLifecycleVersion <= 0 || targetGeneration <= 0) {
            throw new IllegalArgumentException("invalid discovery versions");
        }
        channels = List.copyOf(channels == null ? List.of() : channels);
        ValidationFingerprint.require(materialFingerprint, "materialFingerprint");
        if (!Set.of(
                        "SEARCH",
                        "ARTICLE_CLAIM",
                        "SEARCH+ARTICLE_CLAIM",
                        "PROPOSITION",
                        "UNKNOWN_TIME",
                        "IMPACT_EXPOSURE",
                        "SEARCH+IMPACT_EXPOSURE",
                        "ARTICLE_CLAIM+IMPACT_EXPOSURE",
                        "SEARCH+ARTICLE_CLAIM+IMPACT_EXPOSURE",
                        "PROPOSITION+IMPACT_EXPOSURE",
                        "UNKNOWN_TIME+IMPACT_EXPOSURE",
                        "PROPOSITION_PENDING_BINDING",
                        "PROPOSITION_PENDING_BINDING+IMPACT_EXPOSURE")
                .contains(origin)) {
            throw new IllegalArgumentException("unknown discovery origin: " + origin);
        }
    }

    /** Semantic deduplication key of the discovery together with its hypothesis. */
    public String fingerprint(UUID hypothesisId) {
        var channelMaterial =
                channels.stream().map(DiscoveryChannel::canonical).sorted().collect(Collectors.joining(","));
        return ValidationFingerprint.sha256(String.join(
                "|",
                "hypothesis-discovery-v2",
                hypothesisId.toString(),
                candidateId.toString(),
                Long.toString(candidateLifecycleVersion),
                evaluationFingerprint,
                runId.toString(),
                Long.toString(targetGeneration),
                origin,
                materialFingerprint,
                channelMaterial));
    }
}
