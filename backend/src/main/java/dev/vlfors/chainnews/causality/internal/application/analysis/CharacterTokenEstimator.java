package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.application.port.AnalysisTokenEstimator;
import dev.vlfors.chainnews.causality.internal.domain.EventFacts;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;

/**
 * Conservative character-based estimate (about four characters per token) with the safety
 * margin applied to every input value. The configured per-pair output reserve is itself the
 * conservative output budget, so output is not inflated again. The fixed part covers the
 * stable prompt prefix and schema.
 */
public final class CharacterTokenEstimator implements AnalysisTokenEstimator {
    private static final int CHARS_PER_TOKEN = 4;
    private static final int EVENT_OVERHEAD_CHARS = 160;
    private static final int ENTITY_CHARS = 24;
    private static final int EVIDENCE_OVERHEAD_CHARS = 96;
    private static final int PAIR_CHARS = 120;

    private final String version;
    private final long fixedPromptChars;
    private final double margin;
    private final long reservedOutputPerPair;

    public CharacterTokenEstimator(String version, long fixedPromptChars, double margin, long reservedOutputPerPair) {
        if (margin < 0 || margin >= 1 || fixedPromptChars < 0 || reservedOutputPerPair <= 0) {
            throw new IllegalArgumentException("invalid token estimator configuration");
        }
        this.version = version;
        this.fixedPromptChars = fixedPromptChars;
        this.margin = margin;
        this.reservedOutputPerPair = reservedOutputPerPair;
    }

    @Override
    public String version() {
        return version;
    }

    @Override
    public long fixedInputTokens() {
        return tokens(fixedPromptChars);
    }

    @Override
    public long eventTokens(EventFacts facts) {
        return tokens(EVENT_OVERHEAD_CHARS
                + facts.eventType().length()
                + (long) facts.entities().size() * ENTITY_CHARS);
    }

    @Override
    public long evidenceTokens(EvidenceItem item) {
        return tokens(EVIDENCE_OVERHEAD_CHARS
                + item.publisher().length()
                + item.statement().length());
    }

    @Override
    public long pairInputTokens() {
        return tokens(PAIR_CHARS);
    }

    @Override
    public long outputTokens(int pairs) {
        return (long) pairs * reservedOutputPerPair;
    }

    private long tokens(long chars) {
        return (long) Math.ceil(Math.ceil((double) chars / CHARS_PER_TOKEN) * (1 + margin));
    }
}
