package dev.vlfors.chainnews.events.causalcontext;

import java.util.Objects;

/**
 * Exact-version lookup outcome. {@code STALE} means a newer facts version already exists;
 * {@code HISTORY_MISSING} means the requested version is current (or unknown) but has no history.
 */
public record EventContextResult(
        EventContextRequest request,
        Status status,
        long currentEventFactsVersion,
        CausalEventFacts facts,
        EventEvidenceSet evidence) {
    public enum Status {
        FOUND,
        STALE,
        HISTORY_MISSING
    }

    public EventContextResult {
        Objects.requireNonNull(request, "request must not be null");
        Objects.requireNonNull(status, "status must not be null");
        if (status == Status.FOUND && (facts == null || evidence == null)) {
            throw new IllegalArgumentException("found context requires facts and evidence");
        }
    }
}
