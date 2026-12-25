package dev.vlfors.chainnews.candidates.internal.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** One independent discovery contribution to a directed candidate pair. */
public record DiscoveryChannel(
        String channel,
        String channelVersion,
        int rank,
        CandidateSignals scoreComponents,
        String quotaDecision,
        List<String> reasonCodes,
        Fingerprint materialFingerprint) {
    public static final String ANCHOR = "ANCHOR";
    public static final String PROPOSITION = "PROPOSITION";
    public static final String IMPACT_EXPOSURE = "IMPACT_EXPOSURE";
    public static final String SELECTED = "SELECTED";
    public static final String RETAINED = "RETAINED_NOT_SELECTED";

    public DiscoveryChannel {
        if (!Set.of(ANCHOR, PROPOSITION, IMPACT_EXPOSURE).contains(channel)) {
            throw new IllegalArgumentException("unknown discovery channel: " + channel);
        }
        if (channelVersion == null || channelVersion.isBlank() || channelVersion.length() > 100) {
            throw new IllegalArgumentException("invalid discovery channel version");
        }
        if (rank <= 0) throw new IllegalArgumentException("channel rank must be positive");
        Objects.requireNonNull(scoreComponents, "scoreComponents must not be null");
        if (!Set.of(SELECTED, RETAINED).contains(quotaDecision)) {
            throw new IllegalArgumentException("unknown quota decision: " + quotaDecision);
        }
        reasonCodes = List.copyOf(Objects.requireNonNull(reasonCodes, "reasonCodes must not be null"));
        if (reasonCodes.stream().anyMatch(code -> code == null || code.isBlank() || code.length() > 64)) {
            throw new IllegalArgumentException("invalid discovery reason code");
        }
        Objects.requireNonNull(materialFingerprint, "materialFingerprint must not be null");
    }

    public DiscoveryChannel selectedAt(int selectedRank) {
        return new DiscoveryChannel(
                channel, channelVersion, selectedRank, scoreComponents, SELECTED, reasonCodes, materialFingerprint);
    }

    public DiscoveryChannel retained() {
        return new DiscoveryChannel(
                channel, channelVersion, rank, scoreComponents, RETAINED, reasonCodes, materialFingerprint);
    }

    public static DiscoveryChannel legacy(
            String origin, int rank, CandidateSignals signals, Fingerprint evaluationFingerprint, boolean selected) {
        Objects.requireNonNull(origin, "origin must not be null");
        var channel = origin.contains(DiscoveryChannel.IMPACT_EXPOSURE)
                        && !origin.contains("SEARCH")
                        && !origin.contains("ARTICLE_CLAIM")
                        && !origin.contains("PROPOSITION")
                        && !origin.contains("UNKNOWN_TIME")
                ? IMPACT_EXPOSURE
                : origin.contains("ARTICLE_CLAIM") || origin.contains("PROPOSITION") ? PROPOSITION : ANCHOR;
        var version = switch (origin) {
            case "UNKNOWN_TIME" -> "anchor-unknown-time-v1";
            case "ARTICLE_CLAIM" -> "legacy-article-claim-v1";
            case "PROPOSITION_PENDING_BINDING" -> "proposition-pending-binding-v1";
            case "PROPOSITION" -> "proposition-v2";
            case "IMPACT_EXPOSURE" -> "impact-exposure-v1";
            default -> "anchor-search-v1";
        };
        return new DiscoveryChannel(
                channel,
                version,
                rank,
                signals,
                selected ? SELECTED : RETAINED,
                signals.reasonCodes(),
                Fingerprint.sha256("discovery-channel-v1|" + origin + "|" + evaluationFingerprint.value()));
    }

    /** Decodes the rollback-compatible composite origin into independent channel records. */
    public static List<DiscoveryChannel> legacyAll(
            String origin, int rank, CandidateSignals signals, Fingerprint evaluationFingerprint, boolean selected) {
        Objects.requireNonNull(origin, "origin must not be null");
        var result = new ArrayList<DiscoveryChannel>();
        if (origin.contains("SEARCH") || origin.contains("UNKNOWN_TIME")) {
            result.add(legacy(
                    origin.contains("UNKNOWN_TIME") ? "UNKNOWN_TIME" : "SEARCH",
                    rank,
                    signals,
                    evaluationFingerprint,
                    selected));
        }
        if (origin.contains("ARTICLE_CLAIM") || origin.contains("PROPOSITION")) {
            var part = origin.contains("PROPOSITION_PENDING_BINDING")
                    ? "PROPOSITION_PENDING_BINDING"
                    : origin.contains("ARTICLE_CLAIM") ? "ARTICLE_CLAIM" : "PROPOSITION";
            result.add(legacy(part, rank, signals, evaluationFingerprint, selected));
        }
        if (origin.contains(IMPACT_EXPOSURE)) {
            result.add(legacy(IMPACT_EXPOSURE, rank, signals, evaluationFingerprint, selected));
        }
        if (result.isEmpty()) result.add(legacy(origin, rank, signals, evaluationFingerprint, selected));
        return List.copyOf(result);
    }
}
