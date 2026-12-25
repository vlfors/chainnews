package dev.vlfors.chainnews.validation.internal.domain;

/** Latest policy view of a hypothesis; {@code ACTIVE} means registered and not yet decided. */
public enum HypothesisStatus {
    ACTIVE,
    DEFERRED,
    REJECTED,
    ACCEPTED;

    public static HypothesisStatus of(DecisionOutcome outcome) {
        return switch (outcome) {
            case ACCEPT -> ACCEPTED;
            case REJECT -> REJECTED;
            case DEFER -> DEFERRED;
        };
    }
}
