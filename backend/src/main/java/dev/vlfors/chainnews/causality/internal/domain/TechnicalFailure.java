package dev.vlfors.chainnews.causality.internal.domain;

/**
 * Machine-readable class of a stored technical block code. The code stays the persisted identity;
 * category and stage are derived so a report can name the failure without a raw provider response.
 */
public record TechnicalFailure(String category, String stage, String code) {
    public TechnicalFailure {
        if (category == null || category.isBlank() || stage == null || stage.isBlank()) {
            throw new IllegalArgumentException("technical failure category and stage are required");
        }
        code = code == null ? "" : code;
    }

    public static TechnicalFailure classify(String code) {
        var value = code == null ? "" : code.strip();
        if (value.isEmpty()) return new TechnicalFailure("unclassified", "missing-code", "");
        if ("STALE_BEFORE_DISPATCH".equals(value)) return new TechnicalFailure("DISPATCH", "before-dispatch", value);
        if ("ANALYSIS_NOT_FOUND".equals(value)) return new TechnicalFailure("persistence", "analysis-missing", value);
        if (value.startsWith("SCHEMA")) return new TechnicalFailure("response-decode", "response", value);
        if (value.startsWith("SEMANTIC")) return new TechnicalFailure("semantic-contract", "response", value);
        if ("PROVIDER_RETRY_EXHAUSTED".equals(value) || value.endsWith("_EXHAUSTED")) {
            return new TechnicalFailure("retry-exhausted", "provider-call", value);
        }
        if (value.contains("PROVIDERCALL") || value.contains("PROVIDER_")) {
            return new TechnicalFailure("provider-transport", "provider-call", value);
        }
        if (value.contains("CONTRACT")
                || value.contains("SCHEMA")
                || value.contains("DECODE")
                || value.contains("JSON")) {
            return new TechnicalFailure("response-decode", "response", value);
        }
        if (value.startsWith("EVIDENCE_")
                || value.startsWith("IDENTITY")
                || value.startsWith("TEMPORAL_")
                || value.startsWith("ANALYSIS_")
                || value.startsWith("ASSESSMENT_")
                || value.startsWith("UNKNOWN_")) {
            return new TechnicalFailure("hard-check", value.toLowerCase(), value);
        }
        if (value.startsWith("ADJUDICATOR_")) return new TechnicalFailure("response-decode", "adjudicator", value);
        return new TechnicalFailure("unclassified", "other", value);
    }
}
