package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.internal.domain.TargetAnalysisGroup;

import java.util.List;

/** Paged initial export of active target sets; same groups as the online manifests. */
public interface ActiveCandidateTargetSetBootstrapReader {
    record Page(List<TargetAnalysisGroup> groups, String nextCursor) {
        public Page {
            groups = List.copyOf(groups);
        }
    }

    Page readAfter(String cursor, int pageSize);
}
