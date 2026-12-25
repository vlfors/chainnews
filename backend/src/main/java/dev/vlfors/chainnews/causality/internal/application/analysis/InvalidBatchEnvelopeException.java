package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.util.List;

/** Response that is still schema-invalid after the single repair; creates no pair results. */
public class InvalidBatchEnvelopeException extends RuntimeException {
    private final List<String> errors;
    private final ProviderCall call;

    public InvalidBatchEnvelopeException(List<String> errors, ProviderCall call) {
        super("invalid causal batch envelope: " + errors.size() + " errors");
        this.errors = List.copyOf(errors.stream().limit(20).toList());
        this.call = call;
    }

    public List<String> errors() {
        return errors;
    }

    public ProviderCall call() {
        return call;
    }
}
