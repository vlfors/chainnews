package dev.vlfors.chainnews.causality.internal.application.analysis;

/** ONLINE work waits at most the online bound; BACKFILL may wait longer to fill batches. */
public enum GroupOrigin {
    ONLINE,
    BACKFILL
}
