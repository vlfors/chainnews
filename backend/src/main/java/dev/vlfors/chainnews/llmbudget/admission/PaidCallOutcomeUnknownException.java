package dev.vlfors.chainnews.llmbudget.admission;

/** A primary extraction call requires reconciliation before it can be dispatched again. */
public final class PaidCallOutcomeUnknownException extends IllegalStateException {
    private final String failureCode;

    public PaidCallOutcomeUnknownException(String failureCode, Throwable cause) {
        super("paid call outcome unknown: " + failureCode, cause);
        this.failureCode = failureCode;
    }

    public String failureCode() {
        return failureCode;
    }
}
