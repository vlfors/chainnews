package dev.vlfors.chainnews.ingestion.internal.adapter.http;

import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceException;

public final class UnsafeNewsUrlException extends NewsSourceException {

    public UnsafeNewsUrlException(String message) {
        super(message);
    }
}
