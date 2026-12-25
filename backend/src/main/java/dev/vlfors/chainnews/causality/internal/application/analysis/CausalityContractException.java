package dev.vlfors.chainnews.causality.internal.application.analysis;

/** Permanent input/contract violation; never heals on retry and goes to the DLT. */
public class CausalityContractException extends IllegalArgumentException {
    public CausalityContractException(String safeMessage) {
        super(safeMessage);
    }
}
