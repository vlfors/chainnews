package dev.vlfors.chainnews.events.internal.application.resolution;

import dev.vlfors.chainnews.events.internal.application.extraction.MentionDisposition;
import dev.vlfors.chainnews.events.internal.application.extraction.ProgressionDecision;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.EventResolutionDecision;
import dev.vlfors.chainnews.events.internal.application.resolution.write.EventResolutionWriteResult;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Outcome of one orchestration call, including retained-only mentions. */
public record ResolveEventMentionResult(
        UUID mentionId,
        ProgressionDecision progression,
        Optional<EventResolutionDecision> decision,
        Optional<EventResolutionWriteResult> persistedResult,
        int attempts) {

    public ResolveEventMentionResult {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        Objects.requireNonNull(progression, "progression must not be null");
        decision = Objects.requireNonNull(decision, "decision must not be null");
        persistedResult = Objects.requireNonNull(persistedResult, "persistedResult must not be null");
        if (attempts < 0) {
            throw new IllegalArgumentException("attempts must not be negative");
        }
        var resolves = progression.disposition() == MentionDisposition.RESOLVE;
        if (resolves != decision.isPresent() || resolves != persistedResult.isPresent()) {
            throw new IllegalArgumentException(
                    "RESOLVE requires decision and persisted result; RETAIN_ONLY forbids them");
        }
        if (resolves && attempts == 0) {
            throw new IllegalArgumentException("resolved result requires at least one attempt");
        }
        if (!resolves && attempts != 0) {
            throw new IllegalArgumentException("retained result must not contain resolution attempts");
        }
        if (decision.isPresent()
                && decision.orElseThrow().outcome()
                        != persistedResult.orElseThrow().outcome()) {
            throw new IllegalArgumentException("decision and persisted result outcomes must match");
        }
    }

    public static ResolveEventMentionResult retained(UUID mentionId, ProgressionDecision progression) {
        return new ResolveEventMentionResult(mentionId, progression, Optional.empty(), Optional.empty(), 0);
    }

    public static ResolveEventMentionResult resolved(
            UUID mentionId,
            ProgressionDecision progression,
            EventResolutionDecision decision,
            EventResolutionWriteResult persistedResult,
            int attempts) {
        return new ResolveEventMentionResult(
                mentionId, progression, Optional.of(decision), Optional.of(persistedResult), attempts);
    }
}
