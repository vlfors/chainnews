package dev.vlfors.chainnews.validation.internal.domain;

/** Explicit upstream-to-validation evidence vocabulary boundary. */
public enum EvidenceSignal {
    SOURCE_ASSERTED,
    CROSS_SOURCE_SUPPORTED,
    MODEL_ONLY;

    public EvidenceLevel evidenceLevel() {
        return switch (this) {
            case SOURCE_ASSERTED -> EvidenceLevel.REPORTED;
            case CROSS_SOURCE_SUPPORTED -> EvidenceLevel.SUPPORTED;
            case MODEL_ONLY -> EvidenceLevel.HYPOTHESIZED;
        };
    }
}
