package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.internal.application.analysis.BatchSummary;
import dev.vlfors.chainnews.causality.internal.domain.AnalysisResult;

/** Writes completion contracts to the transactional outbox inside the caller's transaction. */
public interface CausalAssessmentPublisher {
    void completed(AnalysisResult result);

    void batchCompleted(BatchSummary summary);
}
