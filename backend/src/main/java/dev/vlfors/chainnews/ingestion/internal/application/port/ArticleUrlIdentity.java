package dev.vlfors.chainnews.ingestion.internal.application.port;

import java.net.URI;
import java.util.Objects;

public record ArticleUrlIdentity(ArticleUrlIdentityKind kind, URI url) {

    public ArticleUrlIdentity {
        Objects.requireNonNull(kind, "kind must not be null");
        Objects.requireNonNull(url, "url must not be null");
        if (url.getHost() == null
                || (!"http".equalsIgnoreCase(url.getScheme()) && !"https".equalsIgnoreCase(url.getScheme()))) {
            throw new IllegalArgumentException("url must be an absolute HTTP URL");
        }
    }
}
