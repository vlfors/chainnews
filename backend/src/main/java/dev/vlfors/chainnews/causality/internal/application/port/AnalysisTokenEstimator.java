package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.internal.domain.EventFacts;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;

/**
 * Conservative token estimate before a provider call. Every value already includes the
 * safety margin; a change of provider, model or prompt changes {@link #version()}.
 */
public interface AnalysisTokenEstimator {
    String version();

    long fixedInputTokens();

    long eventTokens(EventFacts facts);

    long evidenceTokens(EvidenceItem item);

    long pairInputTokens();

    long outputTokens(int pairs);
}
