package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.application.ValidationContractException;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.ReasonCode;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * REL-70: activates a relation from the final verdict's own fields. Cue, polarity, shared entity,
 * exact date and temporal impossibility are not gates.
 */
public final class FinalVerdictActivation {
    public static final String VERSION = "final-verdict-activation-v4";
    public static final int CONTRACT_VERSION = 2;

    private FinalVerdictActivation() {}

    public record Verdict(
            int contractVersion,
            String outcome,
            String direction,
            String evidenceLevel,
            String relationType,
            UUID sourceEventId,
            UUID targetEventId,
            boolean evidenceResolved,
            boolean pairBound,
            boolean currentSnapshot,
            String materialFingerprint,
            List<String> citedEvidenceIds,
            List<String> directionEvidenceIds,
            List<String> supportingEvidenceIds,
            List<String> counterEvidenceIds,
            List<String> alternativeEvidenceIds,
            List<String> mechanismEvidenceIds,
            List<EvidenceProof> evidenceCatalog) {
        /** @deprecated Reads early schema-2 messages. New verdicts must provide explicit evidence roles. */
        @Deprecated
        public Verdict(
                int contractVersion,
                String outcome,
                String direction,
                String evidenceLevel,
                String relationType,
                UUID sourceEventId,
                UUID targetEventId,
                boolean evidenceResolved,
                boolean pairBound,
                boolean currentSnapshot,
                String materialFingerprint,
                List<String> citedEvidenceIds,
                List<String> directionEvidenceIds,
                List<EvidenceProof> evidenceCatalog) {
            this(
                    contractVersion,
                    outcome,
                    direction,
                    evidenceLevel,
                    relationType,
                    sourceEventId,
                    targetEventId,
                    evidenceResolved,
                    pairBound,
                    currentSnapshot,
                    materialFingerprint,
                    citedEvidenceIds,
                    directionEvidenceIds,
                    citedEvidenceIds,
                    List.of(),
                    List.of(),
                    List.of(),
                    evidenceCatalog);
        }

        /** Compatibility constructor for schema-2 messages without an explicit mechanism evidence role. */
        public Verdict(
                int contractVersion,
                String outcome,
                String direction,
                String evidenceLevel,
                String relationType,
                UUID sourceEventId,
                UUID targetEventId,
                boolean evidenceResolved,
                boolean pairBound,
                boolean currentSnapshot,
                String materialFingerprint,
                List<String> citedEvidenceIds,
                List<String> directionEvidenceIds,
                List<String> supportingEvidenceIds,
                List<String> counterEvidenceIds,
                List<String> alternativeEvidenceIds,
                List<EvidenceProof> evidenceCatalog) {
            this(
                    contractVersion,
                    outcome,
                    direction,
                    evidenceLevel,
                    relationType,
                    sourceEventId,
                    targetEventId,
                    evidenceResolved,
                    pairBound,
                    currentSnapshot,
                    materialFingerprint,
                    citedEvidenceIds,
                    directionEvidenceIds,
                    supportingEvidenceIds,
                    counterEvidenceIds,
                    alternativeEvidenceIds,
                    List.of(),
                    evidenceCatalog);
        }
    }

    public record EvidenceProof(
            String evidenceId,
            UUID eventId,
            UUID mentionId,
            UUID articleId,
            String contentHash,
            Integer startOffset,
            Integer endOffset,
            String quoteHash,
            UUID claimId,
            UUID causeEventId,
            UUID effectEventId,
            String bindingState,
            boolean canonical) {
        boolean complete() {
            return evidenceId != null
                    && !evidenceId.isBlank()
                    && eventId != null
                    && mentionId != null
                    && articleId != null
                    && contentHash != null
                    && contentHash.matches("[0-9a-f]{64}")
                    && startOffset != null
                    && endOffset != null
                    && startOffset >= 0
                    && endOffset > startOffset
                    && quoteHash != null
                    && quoteHash.matches("[0-9a-f]{64}");
        }
    }

    public record Result(DecisionOutcome outcome, List<ReasonCode> reasons, String evidenceLevel) {}

    public static Result decide(Verdict verdict) {
        Objects.requireNonNull(verdict, "verdict must not be null");
        if (verdict.contractVersion() != CONTRACT_VERSION) {
            throw new ValidationContractException("unsupported final verdict contract");
        }
        if (verdict.sourceEventId() == null
                || verdict.targetEventId() == null
                || verdict.sourceEventId().equals(verdict.targetEventId())) {
            throw new ValidationContractException("a final verdict joins two distinct events");
        }
        if (!verdict.pairBound()) throw new ValidationContractException("final verdict does not bind this pair");
        if (!verdict.currentSnapshot()) throw new ValidationContractException("final verdict dossier is stale");
        if (verdict.materialFingerprint() == null
                || !verdict.materialFingerprint().matches("[0-9a-f]{64}")) {
            throw new ValidationContractException("invalid final verdict material fingerprint");
        }
        if (!Set.of("REPORTED", "SUPPORTED", "HYPOTHESIZED").contains(verdict.evidenceLevel())) {
            throw new ValidationContractException("unsupported final verdict evidence level");
        }
        if (!Set.of("FORWARD", "REVERSE", "COMMON_CAUSE", "UNRESOLVED").contains(verdict.direction())) {
            throw new ValidationContractException("unsupported final verdict direction");
        }
        var outcome = Objects.requireNonNull(verdict.outcome(), "outcome");
        if (Set.of("TECHNICAL_BLOCKED", "PENDING_BUDGET", "DEFERRED_NO_GROUNDED_CONTEXT")
                .contains(outcome)) {
            return new Result(DecisionOutcome.DEFER, List.of(ReasonCode.LLM_UNRESOLVED), verdict.evidenceLevel());
        }
        if ("LLM_UNRESOLVED".equals(outcome)) {
            if (verdict.relationType() != null) {
                throw new ValidationContractException("an unresolved verdict cannot name a relation type");
            }
            return new Result(DecisionOutcome.DEFER, List.of(ReasonCode.LLM_UNRESOLVED), verdict.evidenceLevel());
        }
        if ("LLM_REJECT".equals(outcome)) {
            if (verdict.relationType() != null) {
                throw new ValidationContractException("a rejection cannot name a relation type");
            }
            if (!verdict.evidenceResolved()) {
                return new Result(DecisionOutcome.DEFER, List.of(ReasonCode.LLM_UNRESOLVED), verdict.evidenceLevel());
            }
        } else if ("LLM_ACCEPT".equals(outcome)) {
            if (!verdict.evidenceResolved()) {
                throw new ValidationContractException("accepted final verdict evidence does not resolve this pair");
            }
        } else {
            throw new ValidationContractException("unsupported final verdict outcome");
        }
        var catalog = Objects.requireNonNull(verdict.evidenceCatalog(), "evidenceCatalog").stream()
                .collect(Collectors.toMap(EvidenceProof::evidenceId, Function.identity(), (first, ignored) -> first));
        var cited = Set.copyOf(Objects.requireNonNull(verdict.citedEvidenceIds(), "citedEvidenceIds"));
        var direction = Set.copyOf(Objects.requireNonNull(verdict.directionEvidenceIds(), "directionEvidenceIds"));
        var supporting = Set.copyOf(Objects.requireNonNull(verdict.supportingEvidenceIds(), "supportingEvidenceIds"));
        var counter = Set.copyOf(Objects.requireNonNull(verdict.counterEvidenceIds(), "counterEvidenceIds"));
        var alternatives =
                Set.copyOf(Objects.requireNonNull(verdict.alternativeEvidenceIds(), "alternativeEvidenceIds"));
        var mechanism = Set.copyOf(Objects.requireNonNull(verdict.mechanismEvidenceIds(), "mechanismEvidenceIds"));
        var roles = new HashSet<String>();
        roles.addAll(supporting);
        roles.addAll(counter);
        roles.addAll(alternatives);
        if (cited.isEmpty()
                || !catalog.keySet().containsAll(cited)
                || !cited.equals(roles)
                || !supporting.containsAll(direction)
                || !supporting.containsAll(mechanism)
                || cited.stream().map(catalog::get).anyMatch(proof -> !proof.complete())
                || supporting.stream()
                        .map(catalog::get)
                        .anyMatch(proof -> proof == null
                                || (!Set.of(verdict.sourceEventId(), verdict.targetEventId())
                                                .contains(proof.eventId())
                                        && !mechanism.contains(proof.evidenceId()))
                                || proof.claimId() != null
                                        && (!proof.canonical()
                                                || !Set.of("BOUND", "LEGACY_BOUND")
                                                        .contains(proof.bindingState())))) {
            throw new ValidationContractException("final verdict cites unresolved or foreign evidence");
        }
        for (var id : direction) {
            var proof = catalog.get(id);
            if (proof == null || proof.claimId() == null) continue;
            var binds = switch (verdict.direction()) {
                case "FORWARD" ->
                    verdict.sourceEventId().equals(proof.causeEventId())
                            && verdict.targetEventId().equals(proof.effectEventId());
                case "REVERSE" ->
                    verdict.targetEventId().equals(proof.causeEventId())
                            && verdict.sourceEventId().equals(proof.effectEventId());
                case "COMMON_CAUSE", "UNRESOLVED" -> true;
                default -> false;
            };
            if (!binds) throw new ValidationContractException("direction evidence binds another pair");
        }
        var level = verdict.evidenceLevel();
        return switch (outcome) {
            case "LLM_ACCEPT" -> accept(verdict, level);
            case "LLM_REJECT" -> new Result(DecisionOutcome.REJECT, List.of(ReasonCode.LLM_REJECTED), level);
            default -> throw new IllegalStateException("outcome was validated before evidence activation");
        };
    }

    private static Result accept(Verdict verdict, String level) {
        if (verdict.relationType() == null || verdict.relationType().isBlank()) {
            throw new ValidationContractException("an acceptance names a relation type");
        }
        if (!"FORWARD".equals(verdict.direction())) {
            return new Result(DecisionOutcome.DEFER, List.of(ReasonCode.FINAL_VERDICT_DIRECTION), level);
        }
        if (!"REPORTED".equals(level) && !"SUPPORTED".equals(level)) {
            return new Result(DecisionOutcome.DEFER, List.of(ReasonCode.FINAL_VERDICT_HYPOTHESIZED), level);
        }
        return new Result(DecisionOutcome.ACCEPT, List.of(ReasonCode.LLM_ACCEPTED), level);
    }
}
