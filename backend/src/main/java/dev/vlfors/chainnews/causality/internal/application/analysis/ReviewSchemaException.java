package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.util.ArrayList;
import java.util.List;

/**
 * The model returned a verdict that does not match the JSON schema.
 * One structural repair may be attempted. A missing causal cue is not this exception.
 */
public final class ReviewSchemaException extends CausalityContractException {
    private final List<String> violations;

    public ReviewSchemaException(List<String> violations) {
        super(String.join("; ", violations));
        this.violations = List.copyOf(violations);
    }

    public List<String> violations() {
        return violations;
    }

    public List<String> codes() {
        var codes = new ArrayList<String>();
        codes.add("SCHEMA_REPAIR_EXHAUSTED");
        violations.stream().limit(8).map(ReviewSchemaException::fit).forEach(codes::add);
        return List.copyOf(codes);
    }

    private static String fit(String violation) {
        var code = "SCHEMA:" + violation;
        return code.length() <= 160 ? code : code.substring(0, 160);
    }
}
