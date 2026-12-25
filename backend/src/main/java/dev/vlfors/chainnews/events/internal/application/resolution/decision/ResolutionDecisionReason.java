package dev.vlfors.chainnews.events.internal.application.resolution.decision;

/** Stable reason explaining why a resolution outcome was selected. */
public enum ResolutionDecisionReason {
    SINGLE_ADMISSIBLE_CANDIDATE(EventResolutionOutcome.ATTACH_EXISTING),
    NO_CANDIDATES(EventResolutionOutcome.CREATE_NEW),
    ALL_CANDIDATES_REJECTED(EventResolutionOutcome.CREATE_NEW),
    /** Retrieval proved that an incomplete first-seen mention has no existing Event to attach to. */
    FIRST_SEEN_INCOMPLETE(EventResolutionOutcome.CREATE_NEW),
    /** Candidates exist, but none is admissible yet; retain the mention in a provisional Event. */
    NO_ADMISSIBLE_CANDIDATE_PROVISIONAL(EventResolutionOutcome.CREATE_NEW),
    MULTIPLE_ADMISSIBLE_CANDIDATES(EventResolutionOutcome.DEFER_AMBIGUOUS),
    UNRESOLVED_CANDIDATE(EventResolutionOutcome.DEFER_AMBIGUOUS),
    ACTIVE_CONCURRENT_BACKLOG(EventResolutionOutcome.DEFER_AMBIGUOUS),
    UNSUPPORTED_EVENT_TYPE(EventResolutionOutcome.DEFER_AMBIGUOUS),
    /** Open-label mention lacks enough grounded identity/time evidence to materialize a provisional Event. */
    UNKNOWN_CLASSIFICATION_UNGROUNDED(EventResolutionOutcome.DEFER_AMBIGUOUS),
    /** A disputed classification cannot keep or create an Event assignment. */
    CLASSIFICATION_DISPUTED(EventResolutionOutcome.DEFER_AMBIGUOUS),
    /** First safe provisional Event for an unresolved open-label mention. */
    FIRST_SEEN_UNKNOWN_CLASSIFICATION(EventResolutionOutcome.CREATE_NEW),
    MISSING_REQUIRED_IDENTITIES(EventResolutionOutcome.DEFER_AMBIGUOUS),
    /** Snapshot was not read because embedding or retrieval failed. A later attempt may read it. */
    RETRIEVAL_UNAVAILABLE(EventResolutionOutcome.DEFER_AMBIGUOUS),
    /** The retry limit was reached. The mention stays unresolved and has no canonical assignment. */
    RETRIEVAL_EXHAUSTED(EventResolutionOutcome.DEFER_AMBIGUOUS);

    private final EventResolutionOutcome expectedOutcome;

    ResolutionDecisionReason(EventResolutionOutcome expectedOutcome) {
        this.expectedOutcome = expectedOutcome;
    }

    public EventResolutionOutcome expectedOutcome() {
        return expectedOutcome;
    }
}
