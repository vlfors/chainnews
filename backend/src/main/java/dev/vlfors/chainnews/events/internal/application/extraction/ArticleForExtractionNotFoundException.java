package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.UUID;

public final class ArticleForExtractionNotFoundException extends IllegalArgumentException {

    public ArticleForExtractionNotFoundException(UUID articleId) {
        super("Article for extraction was not found: " + articleId);
    }
}
