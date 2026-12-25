package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.util.Set;

/** REL-80: one payer per review key, and no provider call for work superseded before dispatch. */
public final class ReviewDispatch {
    public enum Action {
        FRESH_CALL,
        REUSE,
        SUPERSEDED_BEFORE_DISPATCH,
        DUPLICATE_PREVENTED
    }

    private ReviewDispatch() {}

    public static Action decide(boolean superseded, boolean alreadyAnswered) {
        if (superseded) return Action.SUPERSEDED_BEFORE_DISPATCH;
        return alreadyAnswered ? Action.REUSE : Action.FRESH_CALL;
    }

    /** The first worker to add the key pays. A concurrent worker does not. */
    public static boolean claim(Set<String> payers, String reviewKey) {
        return payers.add(reviewKey);
    }
}
