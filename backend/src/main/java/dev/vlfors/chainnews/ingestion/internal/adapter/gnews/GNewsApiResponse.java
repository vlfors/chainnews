package dev.vlfors.chainnews.ingestion.internal.adapter.gnews;

import java.util.List;

record GNewsApiResponse(long totalArticles, List<GNewsApiArticle> articles) {

    GNewsApiResponse {
        articles = articles == null ? List.of() : List.copyOf(articles);
    }
}

record GNewsApiArticle(
        String id,
        String title,
        String description,
        String content,
        String url,
        String image,
        String publishedAt,
        String lang,
        GNewsApiPublisher source) {}

record GNewsApiPublisher(String id, String name, String url, String country) {}
