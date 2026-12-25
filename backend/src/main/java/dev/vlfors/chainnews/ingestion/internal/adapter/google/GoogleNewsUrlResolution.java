package dev.vlfors.chainnews.ingestion.internal.adapter.google;

import java.net.URI;
import java.util.Objects;

record GoogleNewsUrlResolution(URI googleNewsUrl, URI publisherUrl, String failureReason) {

    GoogleNewsUrlResolution {
        Objects.requireNonNull(googleNewsUrl, "googleNewsUrl must not be null");
        if ((publisherUrl == null) == (failureReason == null)) {
            throw new IllegalArgumentException("Exactly one of publisherUrl and failureReason must be present");
        }
        if (failureReason != null && failureReason.isBlank()) {
            throw new IllegalArgumentException("failureReason must not be blank");
        }
    }

    static GoogleNewsUrlResolution resolved(URI googleNewsUrl, URI publisherUrl) {
        return new GoogleNewsUrlResolution(
                googleNewsUrl, Objects.requireNonNull(publisherUrl, "publisherUrl must not be null"), null);
    }

    static GoogleNewsUrlResolution failed(URI googleNewsUrl, String failureReason) {
        return new GoogleNewsUrlResolution(googleNewsUrl, null, failureReason);
    }

    boolean isResolved() {
        return publisherUrl != null;
    }
}
