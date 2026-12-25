package dev.vlfors.chainnews.causality.internal.adapter.context;

import dev.vlfors.chainnews.candidates.targetsets.ActiveCandidateTargetSetReader;
import dev.vlfors.chainnews.causality.internal.adapter.messaging.TargetSetMapper;
import dev.vlfors.chainnews.causality.internal.application.port.ActiveCandidateTargetSetBootstrapReader;
import org.springframework.stereotype.Component;

/** Reads the public active-target-set export; never the Candidate Search tables. */
@Component
class CandidatesTargetSetBootstrapReader implements ActiveCandidateTargetSetBootstrapReader {
    private final ActiveCandidateTargetSetReader reader;

    CandidatesTargetSetBootstrapReader(ActiveCandidateTargetSetReader reader) {
        this.reader = reader;
    }

    @Override
    public Page readAfter(String cursor, int pageSize) {
        var page = reader.readAfter(cursor, pageSize);
        return new Page(page.items().stream().map(TargetSetMapper::map).toList(), page.nextCursor());
    }
}
