package dev.vlfors.chainnews.ingestion.internal.adapter.http;

import java.net.URI;
import java.time.Instant;
import java.util.Objects;

public record FetchedResource(URI finalUri, int statusCode, String mediaType, byte[] body, Instant fetchedAt) {

    public FetchedResource {
        Objects.requireNonNull(finalUri, "finalUri must not be null");
        mediaType = mediaType == null || mediaType.isBlank() ? "application/octet-stream" : mediaType.strip();
        body = body.clone();
        Objects.requireNonNull(fetchedAt, "fetchedAt must not be null");
    }

    @Override
    public byte[] body() {
        return body.clone();
    }

    public boolean isSuccessful() {
        return statusCode >= 200 && statusCode < 300;
    }
}
