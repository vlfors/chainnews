package dev.vlfors.chainnews.candidates.internal.application.generation;

/** REL-72 spend guard. A zero budget admits a free deterministic signature and refuses a paid one. */
public final class ImpactSignatureBudget {
    private ImpactSignatureBudget() {}

    public static void admit(double costUsd, double dailyBudgetUsd, double spentUsd) {
        if (costUsd < 0 || spentUsd < 0 || dailyBudgetUsd < 0) {
            throw new IllegalArgumentException("signature spend must not be negative");
        }
        if (costUsd == 0) return;
        if (spentUsd + costUsd > dailyBudgetUsd) {
            throw new Exhausted();
        }
    }

    /** Terminal for the signature job: a blocked budget is not retried. */
    public static final class Exhausted extends IllegalStateException {
        public Exhausted() {
            super("impact signature budget is exhausted");
        }
    }
}
