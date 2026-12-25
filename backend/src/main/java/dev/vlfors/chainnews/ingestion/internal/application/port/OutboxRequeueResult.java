package dev.vlfors.chainnews.ingestion.internal.application.port;

public enum OutboxRequeueResult {
    REQUEUED,
    NOT_FOUND,
    NOT_DEAD
}
