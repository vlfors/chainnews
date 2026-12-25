package dev.vlfors.chainnews.ingestion.internal.application.port;

public class NewsSourceException extends RuntimeException {

    public NewsSourceException(String message) {
        super(message);
    }

    public NewsSourceException(String message, Throwable cause) {
        super(message, cause);
    }
}
