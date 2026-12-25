package dev.vlfors.chainnews.ingestion.internal.application;

public class IngestionAlreadyRunningException extends RuntimeException {

    public IngestionAlreadyRunningException(String sourceCode) {
        super("News ingestion is already running for source: " + sourceCode);
    }
}
