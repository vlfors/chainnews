package dev.vlfors.chainnews.causality.internal.application.port;

import java.time.Instant;

/** Tokens of paid Luna analysis attempts since a moment (REL-36 spend limit). */
public interface CausalAnalysisSpendReader {

    AnalysisTokens analysisTokensSince(Instant since);

    record AnalysisTokens(long inputTokens, long outputTokens) {}
}
