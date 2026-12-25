package dev.vlfors.chainnews.ingestion.internal.application;

public class NewsSourceDisabledException extends RuntimeException {

    public NewsSourceDisabledException(String sourceCode) {
        super("News source is disabled: " + sourceCode);
    }
}
