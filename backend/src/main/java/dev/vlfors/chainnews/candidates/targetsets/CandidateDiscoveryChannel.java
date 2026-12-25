package dev.vlfors.chainnews.candidates.targetsets;

import java.util.List;
import java.util.Objects;

/** Public immutable contribution of one discovery channel to a selected directed pair. */
public record CandidateDiscoveryChannel(
        String channel,
        String channelVersion,
        int rank,
        CandidatePairSignals scoreComponents,
        String quotaDecision,
        List<String> reasonCodes,
        String materialFingerprint) {
    public CandidateDiscoveryChannel {
        Objects.requireNonNull(channel, "channel must not be null");
        Objects.requireNonNull(channelVersion, "channelVersion must not be null");
        if (rank <= 0) throw new IllegalArgumentException("channel rank must be positive");
        Objects.requireNonNull(scoreComponents, "scoreComponents must not be null");
        Objects.requireNonNull(quotaDecision, "quotaDecision must not be null");
        reasonCodes = List.copyOf(Objects.requireNonNull(reasonCodes, "reasonCodes must not be null"));
        if (materialFingerprint == null || !materialFingerprint.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("invalid channel fingerprint");
        }
    }
}
