package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.EventFacts;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceSet;

import java.util.Objects;

/** Exact-version lookup outcome for one Event. */
public record EventContext(Status status, EventFacts facts, EvidenceSet evidence) {
    public enum Status {
        FOUND,
        STALE,
        HISTORY_MISSING
    }

    public EventContext {
        Objects.requireNonNull(status, "status must not be null");
        if (status == Status.FOUND && (facts == null || evidence == null)) {
            throw new IllegalArgumentException("found context requires facts and evidence");
        }
    }

    public static EventContext of(Status status) {
        return new EventContext(status, null, null);
    }
}
