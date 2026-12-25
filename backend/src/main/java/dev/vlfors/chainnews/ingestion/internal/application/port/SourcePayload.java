package dev.vlfors.chainnews.ingestion.internal.application.port;

import java.net.URI;
import java.time.Instant;
import java.util.Objects;

public record SourcePayload(
        SourcePayloadKind kind, URI originalUrl, URI finalUrl, String mediaType, byte[] body, Instant fetchedAt) {

    public SourcePayload {
        Objects.requireNonNull(kind, "kind must not be null");
        originalUrl = requireHttpUri(originalUrl, "originalUrl");
        finalUrl = requireHttpUri(finalUrl, "finalUrl");
        mediaType = requireText(mediaType, "mediaType");
        Objects.requireNonNull(body, "body must not be null");
        if (body.length == 0) {
            throw new IllegalArgumentException("body must not be empty");
        }
        body = body.clone();
        Objects.requireNonNull(fetchedAt, "fetchedAt must not be null");
    }

    @Override
    public byte[] body() {
        return body.clone();
    }

    private static URI requireHttpUri(URI value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        if (value.getHost() == null
                || (!"http".equalsIgnoreCase(value.getScheme()) && !"https".equalsIgnoreCase(value.getScheme()))) {
            throw new IllegalArgumentException(field + " must be an absolute HTTP URL");
        }
        return value;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.strip();
    }
}
