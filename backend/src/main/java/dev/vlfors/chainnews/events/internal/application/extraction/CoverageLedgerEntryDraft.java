package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.List;

/** One untrusted per-segment entry returned by the bounded coverage audit. */
public record CoverageLedgerEntryDraft(String segmentId, List<String> eventKeys, List<String> ignoredClaims) {
    public CoverageLedgerEntryDraft {
        eventKeys = eventKeys == null ? null : List.copyOf(eventKeys);
        ignoredClaims = ignoredClaims == null ? null : List.copyOf(ignoredClaims);
    }
}
