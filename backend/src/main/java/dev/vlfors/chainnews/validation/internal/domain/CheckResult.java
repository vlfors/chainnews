package dev.vlfors.chainnews.validation.internal.domain;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/** Outcome of one independent verification section with stable reason codes. */
public record CheckResult(Verdict verdict, List<ReasonCode> reasonCodes) {
    public enum Verdict {
        PASS,
        WARN,
        FAIL
    }

    public CheckResult {
        Objects.requireNonNull(verdict, "verdict must not be null");
        reasonCodes = reasonCodes.stream().distinct().sorted().toList();
    }

    /** FAIL codes win over WARN codes; no codes is PASS. */
    public static CheckResult of(
            Collection<ReasonCode> failures, Collection<ReasonCode> warnings, Collection<ReasonCode> notes) {
        var codes = new ArrayList<ReasonCode>(failures);
        codes.addAll(warnings);
        codes.addAll(notes);
        var verdict = !failures.isEmpty() ? Verdict.FAIL : !warnings.isEmpty() ? Verdict.WARN : Verdict.PASS;
        return new CheckResult(verdict, codes);
    }

    public boolean has(ReasonCode code) {
        return reasonCodes.contains(code);
    }
}
