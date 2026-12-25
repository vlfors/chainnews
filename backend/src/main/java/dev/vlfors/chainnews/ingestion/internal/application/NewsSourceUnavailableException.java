package dev.vlfors.chainnews.ingestion.internal.application;

public class NewsSourceUnavailableException extends RuntimeException {

    public NewsSourceUnavailableException(String sourceCode) {
        super("News source is unavailable in this deployment: " + sourceCode);
    }
}
