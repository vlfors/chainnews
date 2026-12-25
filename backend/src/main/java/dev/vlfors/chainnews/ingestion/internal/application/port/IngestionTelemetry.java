package dev.vlfors.chainnews.ingestion.internal.application.port;

/** Records ingestion signals without coupling the use case to Micrometer. */
@FunctionalInterface
public interface IngestionTelemetry {

    void articleIngested();

    /** One provider-side failure of a fetch batch, by source code and bounded failure type. */
    default void fetchFailure(String sourceCode, String failureType) {}

    /** The run completed but its checkpoint could not be saved; the next run repeats the window. */
    default void checkpointSaveFailed(String sourceCode) {}
}
