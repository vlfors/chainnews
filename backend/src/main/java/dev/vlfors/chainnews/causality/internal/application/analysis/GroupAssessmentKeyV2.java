package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;

import java.util.Collection;
import java.util.Objects;

/** Identity of a group-level synthesis over already immutable pair analyses. */
public final class GroupAssessmentKeyV2 {
    public static final String VERSION = "group-input-v2";

    private GroupAssessmentKeyV2() {}

    public static String of(
            String targetFactsFingerprint,
            Collection<String> pairAnalysisKeys,
            Collection<String> materialAlternatives,
            String policyVersion,
            String modelVersion,
            String promptVersion,
            String schemaVersion) {
        Objects.requireNonNull(pairAnalysisKeys, "pairAnalysisKeys must not be null");
        Objects.requireNonNull(materialAlternatives, "materialAlternatives must not be null");
        return CausalFingerprint.sha256(String.join(
                "|",
                VERSION,
                value(targetFactsFingerprint),
                String.join(
                        ",",
                        pairAnalysisKeys.stream()
                                .filter(Objects::nonNull)
                                .sorted()
                                .toList()),
                String.join(
                        ",",
                        materialAlternatives.stream()
                                .filter(Objects::nonNull)
                                .sorted()
                                .toList()),
                value(policyVersion),
                value(modelVersion),
                value(promptVersion),
                value(schemaVersion)));
    }

    private static String value(String value) {
        return value == null || value.isBlank() ? "-" : value;
    }
}
