package dev.vlfors.chainnews.validation.internal.domain;

/** Result of resolving one evidence reference against the exact historical catalog. */
public enum ResolutionStatus {
    RESOLVED_EXACT,
    RESOLVED_BASELINE,
    MISSING,
    FINGERPRINT_MISMATCH,
    TARGET_MISMATCH;

    public boolean resolved() {
        return this == RESOLVED_EXACT || this == RESOLVED_BASELINE;
    }
}
