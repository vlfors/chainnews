package dev.vlfors.chainnews.events.graphprojection;

/**
 * Stable, bounded cursor export of every canonical Event snapshot, ordered by Event ID, used only for
 * graph rebuild. Events are never deleted and have no retired lifecycle yet, so the export is the
 * complete set. Reading a closed or expired export throws {@link IllegalStateException}; a cursor of
 * another export throws {@link IllegalArgumentException}.
 */
public interface EventGraphSnapshotExport {
    int MAX_PAGE_SIZE = 500;

    EventGraphExportHandle open();

    /** {@code cursor} is null for the first page and opaque otherwise. */
    EventGraphSnapshotPage read(String exportId, String cursor, int pageSize);

    void close(String exportId);
}
