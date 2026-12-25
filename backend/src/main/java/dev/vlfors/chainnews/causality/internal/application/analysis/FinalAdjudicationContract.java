package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * REL-69 integrity check. Unknown ids and a direction that does not match the cited
 * claim are technical failures. Temporal assessment and polarity are the reviewer's fields.
 */
public final class FinalAdjudicationContract {
    private FinalAdjudicationContract() {}

    public record CitedEvidence(String evidenceId, UUID causeEventId, UUID effectEventId) {}

    public static void check(
            FinalAdjudication verdict, UUID sourceEventId, UUID targetEventId, List<CitedEvidence> catalog) {
        Objects.requireNonNull(verdict, "verdict must not be null");
        Objects.requireNonNull(sourceEventId, "sourceEventId must not be null");
        Objects.requireNonNull(targetEventId, "targetEventId must not be null");
        if (sourceEventId.equals(targetEventId)) {
            throw new CausalityContractException("a review joins two distinct events");
        }
        if (verdict.evidenceLevel() != verdict.levelSupportedByCaseEvidence()) {
            throw new CausalityContractException("background knowledge without case evidence is HYPOTHESIZED");
        }
        var known = new HashMap<String, CitedEvidence>();
        for (var item : Objects.requireNonNull(catalog, "catalog must not be null")) {
            if (item.evidenceId() != null) known.putIfAbsent(item.evidenceId(), item);
        }
        var cited = new HashSet<String>();
        cited.addAll(verdict.directionEvidenceIds());
        cited.addAll(verdict.caseEvidenceIds());
        cited.addAll(verdict.counterEvidenceIds());
        cited.addAll(verdict.temporalEvidenceIds());
        verdict.mechanismSteps().forEach(step -> cited.addAll(step.evidenceIds()));
        verdict.alternatives().forEach(alternative -> cited.addAll(alternative.evidenceIds()));
        if (cited.isEmpty() || !known.keySet().containsAll(cited)) {
            throw new CausalityContractException("review cites evidence outside the supplied catalog");
        }
        for (var id : verdict.directionEvidenceIds()) {
            var item = known.get(id);
            if (item.causeEventId() == null) continue;
            if (!binds(verdict.direction(), sourceEventId, targetEventId, item)) {
                throw new CausalityContractException("review direction does not bind the cited claim");
            }
        }
    }

    private static boolean binds(FinalAdjudication.Direction direction, UUID source, UUID target, CitedEvidence claim) {
        return switch (direction) {
            case FORWARD -> source.equals(claim.causeEventId()) && target.equals(claim.effectEventId());
            case REVERSE -> target.equals(claim.causeEventId()) && source.equals(claim.effectEventId());
            case COMMON_CAUSE, UNRESOLVED -> true;
        };
    }
}
