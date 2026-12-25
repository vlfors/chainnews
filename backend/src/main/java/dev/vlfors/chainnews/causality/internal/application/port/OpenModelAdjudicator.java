package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.internal.application.analysis.OpenModelAdjudication;
import dev.vlfors.chainnews.causality.internal.application.analysis.OpenPendingModelReview;

public interface OpenModelAdjudicator {
    OpenModelAdjudication adjudicate(OpenPendingModelReview review);
}
