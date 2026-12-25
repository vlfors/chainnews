package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Bounded diagnosis of one evidence-contract violation.
 * Stores invalid identifiers, the catalog fingerprint and the allow-list size.
 * Article text and the provider body stay out of this record.
 */
public record SemanticRepairAudit(
        String violation, List<String> invalidEvidenceIds, String catalogFingerprint, int allowedEvidenceCount) {
    public SemanticRepairAudit {
        violation = violation == null ? "" : violation.strip();
        invalidEvidenceIds = invalidEvidenceIds == null
                ? List.of()
                : invalidEvidenceIds.stream()
                        .filter(id -> id != null && !id.isBlank())
                        .map(String::strip)
                        .distinct()
                        .sorted()
                        .toList();
        catalogFingerprint = CausalFingerprint.require(catalogFingerprint, "catalogFingerprint");
        if (allowedEvidenceCount < 0) throw new IllegalArgumentException("allowedEvidenceCount must be >= 0");
    }

    public static boolean repairable(RuntimeException failure) {
        var message = failure.getMessage();
        return "review cites evidence outside the supplied catalog".equals(message)
                || "background knowledge without case evidence is HYPOTHESIZED".equals(message)
                || "review direction does not bind the cited claim".equals(message);
    }

    public static SemanticRepairAudit from(FinalAdjudication verdict, List<String> allowedIds, String violation) {
        var allowed = allowedIds == null
                ? List.<String>of()
                : allowedIds.stream()
                        .filter(id -> id != null && !id.isBlank())
                        .map(String::strip)
                        .distinct()
                        .toList();
        var known = Set.copyOf(allowed);
        var invalid = cited(verdict).stream().filter(id -> !known.contains(id)).toList();
        return new SemanticRepairAudit(violation, invalid, fingerprint(allowed), allowed.size());
    }

    public List<String> blockCodes(boolean exhausted) {
        var codes = new ArrayList<String>();
        codes.add(exhausted ? "SEMANTIC_REPAIR_EXHAUSTED" : "SEMANTIC_UNREPAIRABLE");
        if (!violation.isBlank()) codes.add(fit("SEMANTIC:" + violation));
        codes.add("SEMANTIC:catalog:" + catalogFingerprint);
        codes.add("SEMANTIC:allowed:" + allowedEvidenceCount);
        invalidEvidenceIds.stream()
                .limit(8)
                .map(id -> fit("SEMANTIC:invalid-id:" + id))
                .forEach(codes::add);
        if (invalidEvidenceIds.size() > 8) codes.add("SEMANTIC:invalid-count:" + invalidEvidenceIds.size());
        return List.copyOf(codes);
    }

    public SemanticContractException exception(boolean exhausted) {
        var message = violation.isBlank() ? "semantic contract repair failed" : violation;
        return new SemanticContractException(message, blockCodes(exhausted));
    }

    private static String fingerprint(List<String> allowed) {
        return CausalFingerprint.sha256(
                String.join("\n", allowed.stream().sorted().toList()));
    }

    private static List<String> cited(FinalAdjudication verdict) {
        var cited = new ArrayList<String>();
        cited.addAll(verdict.directionEvidenceIds());
        cited.addAll(verdict.caseEvidenceIds());
        cited.addAll(verdict.counterEvidenceIds());
        cited.addAll(verdict.temporalEvidenceIds());
        verdict.mechanismSteps().forEach(step -> cited.addAll(step.evidenceIds()));
        verdict.alternatives().forEach(alternative -> cited.addAll(alternative.evidenceIds()));
        return cited;
    }

    private static String fit(String code) {
        return code.length() <= 160 ? code : code.substring(0, 160);
    }
}
