package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Explicit operator/publication metadata; it is never inferred from article text. */
public record ReviewRiskRequest(
        UUID hypothesisId,
        boolean publicationRequested,
        boolean highRisk,
        boolean manualReviewRequested,
        List<String> reasonCodes,
        String version) {
    public ReviewRiskRequest {
        Objects.requireNonNull(hypothesisId, "hypothesisId must not be null");
        reasonCodes = List.copyOf(Objects.requireNonNull(reasonCodes, "reasonCodes must not be null"));
        if (version == null || version.isBlank()) throw new IllegalArgumentException("version is required");
    }

    public boolean requested() {
        return publicationRequested || highRisk || manualReviewRequested;
    }
}
