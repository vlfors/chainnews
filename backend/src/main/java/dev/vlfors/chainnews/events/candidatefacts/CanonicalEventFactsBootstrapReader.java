package dev.vlfors.chainnews.events.candidatefacts;

/** Public paged export; callers must treat cursors as opaque. */
public interface CanonicalEventFactsBootstrapReader {
    CanonicalEventFactsPage readAfter(String cursor, int pageSize);
}
