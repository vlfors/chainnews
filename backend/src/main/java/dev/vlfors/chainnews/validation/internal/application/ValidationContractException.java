package dev.vlfors.chainnews.validation.internal.application;

/** Permanent contract violation of an upstream message or detail; never healed by a retry. */
public class ValidationContractException extends RuntimeException {
    public ValidationContractException(String message) {
        super(message);
    }
}
