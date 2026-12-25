package dev.vlfors.chainnews.validation.internal.domain;

/** Reviewer meaning only. Operational failures and queue state must never be encoded as ACCEPTED/REJECTED. */
public enum SemanticState {
    PENDING,
    ACCEPTED,
    REJECTED,
    UNRESOLVED,
    TECHNICAL_BLOCKED;

    public static SemanticState of(DecisionOutcome outcome) {
        return switch (outcome) {
            case ACCEPT -> ACCEPTED;
            case REJECT -> REJECTED;
            case DEFER -> UNRESOLVED;
        };
    }
}
