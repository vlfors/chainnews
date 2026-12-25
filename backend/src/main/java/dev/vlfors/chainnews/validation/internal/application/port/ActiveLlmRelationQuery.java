package dev.vlfors.chainnews.validation.internal.application.port;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Finds hypotheses whose current relation is ACTIVE and rests on a decision with LLM authority. */
public interface ActiveLlmRelationQuery {
    /**
     * @param reviewId     only relations whose decision applied this review; {@code null} for any
     * @param decidedFrom  inclusive lower bound of the LLM decision time; {@code null} for none
     * @param decidedTo    exclusive upper bound of the LLM decision time; {@code null} for none
     */
    List<UUID> activeLlmRelationHypotheses(UUID reviewId, Instant decidedFrom, Instant decidedTo, int limit);
}
