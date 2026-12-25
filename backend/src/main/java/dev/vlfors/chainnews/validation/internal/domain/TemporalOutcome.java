package dev.vlfors.chainnews.validation.internal.domain;

/** Independent temporal verification outcome; a mismatch with stage 2 is always blocking. */
public enum TemporalOutcome {
    TEMPORAL_CONFIRMED(1.0),
    TEMPORAL_INDETERMINATE(0.5),
    TEMPORAL_INCOMPATIBLE(0.0),
    TEMPORAL_ASSESSMENT_MISMATCH(0.0);

    private final double component;

    TemporalOutcome(double component) {
        this.component = component;
    }

    public double component() {
        return component;
    }

    public ReasonCode code() {
        return ReasonCode.valueOf(name());
    }
}
