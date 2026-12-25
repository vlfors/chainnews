package dev.vlfors.chainnews.validation.internal.application;

/** Transient condition, for example a committed analysis not yet visible to the detail reader. */
public class ValidationRetryableException extends RuntimeException {
    public ValidationRetryableException(String message) {
        super(message);
    }
}
