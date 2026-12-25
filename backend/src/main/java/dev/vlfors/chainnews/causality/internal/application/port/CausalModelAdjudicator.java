package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisDetail;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewVerdict;
import dev.vlfors.chainnews.causality.internal.application.analysis.PendingModelReview;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;

/** Stronger-model decision over an immutable analysis and the preceding validation report. */
public interface CausalModelAdjudicator {
    ModelReviewVerdict adjudicate(PendingModelReview request, CausalAnalysisDetail analysis);

    String model(CausalModelTier tier);

    String promptVersion();

    String schemaVersion();
}
