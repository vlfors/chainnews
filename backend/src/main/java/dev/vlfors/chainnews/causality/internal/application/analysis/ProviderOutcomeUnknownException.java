package dev.vlfors.chainnews.causality.internal.application.analysis;

/**
 * A previous paid provider call for the same semantic input was dispatched but never recorded an outcome
 * (the worker died in flight). It must not be retried automatically; only an explicit redrive may pay again.
 */
public final class ProviderOutcomeUnknownException extends RuntimeException {
    public ProviderOutcomeUnknownException(String safeMessage) {
        super(safeMessage, null, false, false);
    }
}
