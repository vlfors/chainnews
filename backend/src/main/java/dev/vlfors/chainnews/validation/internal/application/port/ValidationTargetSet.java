package dev.vlfors.chainnews.validation.internal.application.port;

import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Validation's view of an authoritative candidate target set: every selected directed pair of a run. */
public record ValidationTargetSet(
        UUID messageId,
        UUID runId,
        long targetGeneration,
        UUID targetEventId,
        List<Pair> pairs,
        UUID correlationId,
        UUID causationId) {
    public ValidationTargetSet {
        Objects.requireNonNull(runId, "runId must not be null");
        Objects.requireNonNull(targetEventId, "targetEventId must not be null");
        pairs = List.copyOf(pairs);
    }

    public record Pair(
            UUID candidateId,
            UUID sourceEventId,
            long lifecycleVersion,
            String evaluationFingerprint,
            String origin,
            List<Channel> channels,
            String materialFingerprint) {
        public Pair(UUID candidateId, UUID sourceEventId, long lifecycleVersion, String evaluationFingerprint) {
            this(
                    candidateId,
                    sourceEventId,
                    lifecycleVersion,
                    evaluationFingerprint,
                    "SEARCH",
                    List.of(),
                    evaluationFingerprint);
        }

        public Pair(
                UUID candidateId,
                UUID sourceEventId,
                long lifecycleVersion,
                String evaluationFingerprint,
                String origin) {
            this(
                    candidateId,
                    sourceEventId,
                    lifecycleVersion,
                    evaluationFingerprint,
                    origin,
                    List.of(),
                    evaluationFingerprint);
        }

        public Pair(
                UUID candidateId,
                UUID sourceEventId,
                long lifecycleVersion,
                String evaluationFingerprint,
                String origin,
                List<Channel> channels) {
            this(
                    candidateId,
                    sourceEventId,
                    lifecycleVersion,
                    evaluationFingerprint,
                    origin,
                    channels,
                    evaluationFingerprint);
        }

        public Pair {
            channels = List.copyOf(channels == null ? List.of() : channels);
            if (!ValidationFingerprint.valid(materialFingerprint)) {
                throw new IllegalArgumentException("materialFingerprint must be a sha-256 hash");
            }
        }
    }

    public record Channel(
            String channel,
            String channelVersion,
            int rank,
            Score scoreComponents,
            String quotaDecision,
            List<String> reasonCodes,
            String materialFingerprint) {
        public Channel {
            reasonCodes = List.copyOf(reasonCodes == null ? List.of() : reasonCodes);
        }
    }

    public record Score(
            double score,
            double temporalProximityScore,
            double entityOverlapScore,
            double typeCompatibilityScore,
            int sharedEntityCount,
            long timeDistanceSeconds) {}
}
