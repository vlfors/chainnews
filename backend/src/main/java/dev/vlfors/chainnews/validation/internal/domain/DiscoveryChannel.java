package dev.vlfors.chainnews.validation.internal.domain;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Immutable candidate-channel lineage copied into the hypothesis discovery audit. */
public record DiscoveryChannel(
        String channel,
        String channelVersion,
        int rank,
        ScoreComponents scoreComponents,
        String quotaDecision,
        List<String> reasonCodes,
        String materialFingerprint) {
    public DiscoveryChannel {
        if (!Set.of("ANCHOR", "PROPOSITION", "IMPACT_EXPOSURE").contains(channel)) {
            throw new IllegalArgumentException("unknown discovery channel");
        }
        if (channelVersion == null || channelVersion.isBlank() || rank <= 0) {
            throw new IllegalArgumentException("invalid discovery channel version or rank");
        }
        Objects.requireNonNull(scoreComponents, "scoreComponents must not be null");
        if (!Set.of("SELECTED", "RETAINED_NOT_SELECTED").contains(quotaDecision)) {
            throw new IllegalArgumentException("unknown quota decision");
        }
        reasonCodes = List.copyOf(Objects.requireNonNull(reasonCodes));
        ValidationFingerprint.require(materialFingerprint, "materialFingerprint");
    }

    public String canonical() {
        return String.join("/", channel, channelVersion, Integer.toString(rank), quotaDecision, materialFingerprint);
    }

    public record ScoreComponents(
            double score,
            double temporalProximityScore,
            double entityOverlapScore,
            double typeCompatibilityScore,
            int sharedEntityCount,
            long timeDistanceSeconds) {}
}
