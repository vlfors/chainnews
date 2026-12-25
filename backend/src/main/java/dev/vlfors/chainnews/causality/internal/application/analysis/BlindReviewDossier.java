package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisDetail;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Terra input deliberately excludes Luna conclusion, confidence and rationale. */
public record BlindReviewDossier(
        String version,
        UUID analysisId,
        UUID hypothesisId,
        UUID sourceEventId,
        UUID targetEventId,
        CausalAnalysisDetail.EventSnapshot source,
        CausalAnalysisDetail.EventSnapshot target,
        CausalAnalysisDetail.Temporal temporal,
        List<CausalAnalysisDetail.CatalogEvidence> evidenceCatalog) {
    public static final String VERSION = "blind-review-v1";

    public BlindReviewDossier {
        evidenceCatalog = List.copyOf(Objects.requireNonNull(evidenceCatalog));
    }

    public static BlindReviewDossier from(CausalAnalysisDetail detail) {
        Objects.requireNonNull(detail, "detail must not be null");
        return new BlindReviewDossier(
                VERSION,
                detail.analysisId(),
                detail.hypothesisId(),
                detail.sourceEventId(),
                detail.targetEventId(),
                detail.source(),
                detail.target(),
                detail.temporal(),
                detail.evidenceCatalog());
    }
}
