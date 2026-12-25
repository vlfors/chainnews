package dev.vlfors.chainnews.candidates.internal.application.generation;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateGenerationStore.Replacement;

import java.util.HashSet;
import java.util.UUID;

/** Rejects a run that would hide one discovery channel behind {@code ON CONFLICT DO NOTHING}. */
public final class CandidateSelectionInvariant {
    private CandidateSelectionInvariant() {}

    public static void check(Replacement replacement) {
        var sources = new HashSet<UUID>();
        var ranks = new HashSet<Integer>();
        var selected = 0;
        for (var pair : replacement.ranked()) {
            if (!sources.add(pair.source().eventId())) {
                throw new CandidateSelectionInvariantException(
                        replacement.runId(),
                        replacement.targetEventId(),
                        pair.source().eventId(),
                        "duplicate-source");
            }
            if (!ranks.add(pair.rank())) {
                throw new CandidateSelectionInvariantException(
                        replacement.runId(),
                        replacement.targetEventId(),
                        pair.source().eventId(),
                        "duplicate-rank");
            }
            if (selected < replacement.selectedCount()) selected++;
        }
        if (selected != replacement.selectedCount()) {
            throw new CandidateSelectionInvariantException(
                    replacement.runId(), replacement.targetEventId(), null, "selected-count");
        }
    }
}
