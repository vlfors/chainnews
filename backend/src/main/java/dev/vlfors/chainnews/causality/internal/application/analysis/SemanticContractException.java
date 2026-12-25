package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.util.List;

/**
 * A schema-valid verdict broke the evidence contract. One semantic repair may be attempted.
 * This is not a schema failure and must not enter schema repair.
 */
public final class SemanticContractException extends CausalityContractException {
    private final List<String> codes;

    public SemanticContractException(String safeMessage, List<String> codes) {
        super(safeMessage);
        if (codes == null || codes.isEmpty() || codes.stream().anyMatch(code -> code == null || code.isBlank())) {
            throw new IllegalArgumentException("semantic contract codes are required");
        }
        this.codes = List.copyOf(codes);
    }

    public List<String> codes() {
        return codes;
    }
}
