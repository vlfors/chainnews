package dev.vlfors.chainnews.causality.internal.application.analysis;

/** Timeout, rate limit or provider failure; retried with bounded backoff. */
public class ProviderCallException extends RuntimeException {
    public ProviderCallException(String safeMessage, Throwable cause) {
        super(safeMessage, cause);
    }
}
