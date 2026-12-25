package dev.vlfors.chainnews.validation.internal.domain;

/** Independent, still untrusted dimensions of a typed evidence link. */
public final class EvidenceDimensions {
    public enum Role {
        EXPLICIT_CAUSAL_CLAIM,
        MECHANISM_STATEMENT,
        TEMPORAL_STATEMENT,
        ALTERNATIVE_CAUSE,
        CONTEXT_ONLY
    }

    public enum Position {
        SUPPORTS,
        WEAKENS,
        CONTRADICTS,
        CONTEXT_ONLY
    }

    public enum TargetKind {
        RELATION,
        MECHANISM_STEP,
        EVENT
    }

    public enum AssertionMode {
        EXPLICIT,
        IMPLICIT,
        INFERRED
    }

    public enum Strength {
        WEAK(0.25),
        MODERATE(0.6),
        STRONG(1.0);

        private final double weight;

        Strength(double weight) {
            this.weight = weight;
        }

        public double weight() {
            return weight;
        }

        public boolean material() {
            return this != WEAK;
        }
    }

    public static final String RELATION_REF = "RELATION";
    public static final String SOURCE_REF = "SOURCE";
    public static final String TARGET_REF = "TARGET";

    private EvidenceDimensions() {}
}
