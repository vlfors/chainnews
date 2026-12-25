package dev.vlfors.chainnews.llmbudget.admission;

/** Named operational refusal. It is a scheduling state, never a causal verdict. */
public final class PaidBudgetBlockedException extends RuntimeException {
    private final String reason;

    public PaidBudgetBlockedException(String reason) {
        super("paid provider dispatch blocked: " + reason);
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("reason must not be blank");
        this.reason = reason;
    }

    public String reason() {
        return reason;
    }
}
