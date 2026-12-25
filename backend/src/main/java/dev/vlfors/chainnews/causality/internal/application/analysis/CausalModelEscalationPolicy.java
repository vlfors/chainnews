package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalModelRelationType;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Routes semantic uncertainty to the next model tier and keeps invalid evidence out of LLM calls. */
public final class CausalModelEscalationPolicy {
    public static final String VERSION = "luna-escalation-v1";
    private static final Set<String> HARD_BLOCKS = Set.of(
            "IDENTITY_VIOLATION",
            "ANALYSIS_DETAIL_MISMATCH",
            "STALE_ANALYSIS_GENERATION",
            "EVIDENCE_MISSING",
            "EVIDENCE_FINGERPRINT_MISMATCH",
            "EVIDENCE_TARGET_MISMATCH",
            "ASSESSMENT_CONTRACT_UNSUPPORTED",
            "UNKNOWN_UPSTREAM_CODE");

    public static final String TERRA_REJECTS_LUNA_SUPPORT = "TERRA_REJECTS_LUNA_SUPPORT";
    public static final String TERRA_ACCEPTS_LUNA_NOT_SUPPORTED = "TERRA_ACCEPTS_LUNA_NOT_SUPPORTED";
    public static final String TERRA_RELATION_TYPE_DIFFERS = "TERRA_RELATION_TYPE_DIFFERS";
    public static final String TERRA_UNRESOLVED_LUNA_SUPPORT = "TERRA_UNRESOLVED_LUNA_SUPPORT";
    public static final Set<String> CONFLICT_CODES = Set.of(
            TERRA_REJECTS_LUNA_SUPPORT,
            TERRA_ACCEPTS_LUNA_NOT_SUPPORTED,
            TERRA_RELATION_TYPE_DIFFERS,
            TERRA_UNRESOLVED_LUNA_SUPPORT);

    public record Routing(
            CausalModelReviewOutcome terminalOutcome, CausalModelTier nextTier, List<String> reasonCodes) {
        public boolean escalates() {
            return nextTier != null;
        }
    }

    /** Only a Terra verdict that contradicts Luna reaches Sol; anything else ends at Terra, even when unresolved. */
    public List<String> terraConflicts(
            CausalModelReviewOutcome outcome,
            CausalModelRelationType relationType,
            String lunaConclusion,
            String lunaRecommendedType) {
        var conflicts = new ArrayList<String>();
        if (outcome == CausalModelReviewOutcome.LLM_REJECT && "SUPPORTED".equals(lunaConclusion)) {
            conflicts.add(TERRA_REJECTS_LUNA_SUPPORT);
        }
        if (outcome == CausalModelReviewOutcome.LLM_UNRESOLVED && "SUPPORTED".equals(lunaConclusion)) {
            conflicts.add(TERRA_UNRESOLVED_LUNA_SUPPORT);
        }
        if (outcome == CausalModelReviewOutcome.LLM_ACCEPT) {
            if ("NOT_SUPPORTED".equals(lunaConclusion)) conflicts.add(TERRA_ACCEPTS_LUNA_NOT_SUPPORTED);
            if (lunaRecommendedType != null
                    && relationType != null
                    && !relationType.name().equals(lunaRecommendedType)) {
                conflicts.add(TERRA_RELATION_TYPE_DIFFERS);
            }
        }
        return List.copyOf(conflicts);
    }

    public Routing route(CausalModelTier completedTier, Collection<String> reasonCodes) {
        Objects.requireNonNull(completedTier, "completedTier must not be null");
        Objects.requireNonNull(reasonCodes, "reasonCodes must not be null");
        var codes = reasonCodes.stream()
                .filter(Objects::nonNull)
                .map(String::strip)
                .filter(code -> !code.isEmpty())
                .distinct()
                .sorted()
                .toList();
        var hard = codes.stream().filter(HARD_BLOCKS::contains).toList();
        if (!hard.isEmpty()) return new Routing(CausalModelReviewOutcome.TECHNICAL_BLOCKED, null, hard);
        if (codes.isEmpty()) return new Routing(null, null, List.of());
        return switch (completedTier) {
            case LUNA -> new Routing(null, CausalModelTier.TERRA, codes);
            case TERRA -> {
                var conflicts = codes.stream().filter(CONFLICT_CODES::contains).toList();
                yield new Routing(
                        null,
                        conflicts.isEmpty() ? null : CausalModelTier.SOL,
                        conflicts.isEmpty() ? codes : conflicts);
            }
            case SOL -> new Routing(CausalModelReviewOutcome.LLM_UNRESOLVED, null, codes);
        };
    }
}
