package dev.vlfors.chainnews.ingestion.internal.application;

public class UnknownNewsSourceException extends RuntimeException {

    public UnknownNewsSourceException(String sourceCode) {
        super("Unknown news source: " + sourceCode);
    }
}
