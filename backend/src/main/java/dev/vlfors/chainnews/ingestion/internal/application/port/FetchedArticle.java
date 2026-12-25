package dev.vlfors.chainnews.ingestion.internal.application.port;

import dev.vlfors.chainnews.ingestion.internal.domain.NewsArticle;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

public record FetchedArticle(
        NewsArticle article, List<SourcePayload> payloads, List<ArticleUrlIdentity> urlIdentities) {

    public FetchedArticle {
        Objects.requireNonNull(article, "article must not be null");
        payloads = List.copyOf(payloads);
        urlIdentities = List.copyOf(urlIdentities);
        var kinds = new HashSet<SourcePayloadKind>();
        for (var payload : payloads) {
            if (!kinds.add(payload.kind())) {
                throw new IllegalArgumentException("Only one source payload of each kind is allowed per delivery");
            }
        }
        var identityKinds = EnumSet.noneOf(ArticleUrlIdentityKind.class);
        for (var identity : urlIdentities) {
            if (!identityKinds.add(identity.kind())) {
                throw new IllegalArgumentException("Only one URL identity of each kind is allowed per delivery");
            }
        }
        if (urlIdentities.isEmpty()) {
            throw new IllegalArgumentException("At least one URL identity is required per delivery");
        }
    }

    public FetchedArticle(NewsArticle article, List<SourcePayload> payloads) {
        this(
                article,
                payloads,
                List.of(new ArticleUrlIdentity(ArticleUrlIdentityKind.PROVIDER_URL, article.canonicalUrl())));
    }

    public static FetchedArticle withoutPayload(NewsArticle article) {
        return new FetchedArticle(article, List.of());
    }
}
