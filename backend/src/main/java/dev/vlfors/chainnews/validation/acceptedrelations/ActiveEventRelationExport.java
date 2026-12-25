package dev.vlfors.chainnews.validation.acceptedrelations;

/**
 * Stable, bounded cursor export of every ACTIVE current relation, ordered by relation ID, used only for
 * graph rebuild. Reading a closed or expired export throws {@link IllegalStateException}; a cursor of
 * another export throws {@link IllegalArgumentException}.
 */
public interface ActiveEventRelationExport {
    int MAX_PAGE_SIZE = 500;

    ActiveEventRelationExportHandle open();

    /** {@code cursor} is null for the first page and opaque otherwise. */
    ActiveEventRelationPage read(String exportId, String cursor, int pageSize);

    void close(String exportId);
}
