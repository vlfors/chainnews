package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;

import java.util.List;
import java.util.Objects;

/**
 * REL-69: Luna's case file. Case evidence and background knowledge stay apart,
 * and the direction is stated. Luna does not accept a relation.
 *
 * @deprecated Standalone dossier for prompt v4. Current Luna batches produce {@link AnalysisBatchOutput}.
 */
@Deprecated
public record LunaDossier(
        FinalAdjudication.Direction direction,
        List<String> caseEvidenceIds,
        List<String> backgroundEvidenceIds,
        String rationale) {
    public static final String PROMPT_VERSION = "causal-prompt-v4";

    public LunaDossier {
        Objects.requireNonNull(direction, "direction must not be null");
        caseEvidenceIds = clean(caseEvidenceIds);
        backgroundEvidenceIds = clean(backgroundEvidenceIds);
        if (rationale == null || rationale.isBlank()) throw new IllegalArgumentException("rationale must not be blank");
        rationale = rationale.strip();
    }

    private static List<String> clean(List<String> values) {
        Objects.requireNonNull(values, "evidence ids must not be null");
        if (values.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException("evidence ids must be non-blank");
        }
        return values.stream().map(String::strip).distinct().sorted().toList();
    }
}
