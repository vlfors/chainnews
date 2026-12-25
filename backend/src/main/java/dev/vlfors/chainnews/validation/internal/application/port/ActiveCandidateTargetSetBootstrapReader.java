package dev.vlfors.chainnews.validation.internal.application.port;

import java.util.List;

/** Paged export of already active candidate target sets; same content as the online manifests. */
public interface ActiveCandidateTargetSetBootstrapReader {
    record Page(List<ValidationTargetSet> items, String nextCursor) {
        public Page {
            items = List.copyOf(items);
        }
    }

    Page readAfter(String cursor, int pageSize);
}
