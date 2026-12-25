package dev.vlfors.chainnews.candidates.internal.application.port;

/** Operational signals for Candidate Search. Reason labels stay on a closed set. */
public interface CandidateSearchTelemetry {
    void projection(String outcome);

    void impactedTargets(int count);

    void searchRun(String outcome);

    void pairsEvaluated(String status, String reason, long count);

    void poolSize(String stage, int size);

    void poolTruncated();

    void selectedSize(int size);
    /** Selected pairs of one run by origin: SEARCH, ARTICLE_CLAIM or SEARCH+ARTICLE_CLAIM. */
    default void selected(String origin, long count) {}
    /** Independent channel contribution after directed-pair deduplication. */
    default void selectedChannel(String channel, String version, long count) {}
    /** REL-45: a run whose pool had no eligible source, by the {@code PoolFunnel.emptiedAt} stage. */
    default void emptyPool(String stage) {}

    void activated();

    void invalidated(String reason);

    void duplicateMessage();

    void deadLetter();

    void fencedWorker();

    void auditRowsDeleted(int count);
    /** REL-83/87: requested, skipped_already_dirty, skipped_newer_manifest, or manifest_published. A duplicate group emits nothing. */
    default void targetRefresh(String outcome) {}
}
