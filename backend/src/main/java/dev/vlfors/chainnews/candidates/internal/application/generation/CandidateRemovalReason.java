package dev.vlfors.chainnews.candidates.internal.application.generation;

/** Chooses the invalidation reason for a pair that left the active set. */
public final class CandidateRemovalReason {
    public static final String SEARCH_VERSION_CHANGED = "SEARCH_VERSION_CHANGED";
    public static final String CONFIG_CHANGED = "CONFIG_CHANGED";
    public static final String EVENT_FACTS_CHANGED = "EVENT_FACTS_CHANGED";
    public static final String RANK_DISPLACED = "RANK_DISPLACED";
    public static final String NO_LONGER_ELIGIBLE = "NO_LONGER_ELIGIBLE";

    private CandidateRemovalReason() {}

    public static String of(boolean searchVersionChanged, boolean configChanged, boolean stillEligible) {
        if (searchVersionChanged) return SEARCH_VERSION_CHANGED;
        if (configChanged) return CONFIG_CHANGED;
        if (stillEligible) return RANK_DISPLACED;
        return NO_LONGER_ELIGIBLE;
    }
}
