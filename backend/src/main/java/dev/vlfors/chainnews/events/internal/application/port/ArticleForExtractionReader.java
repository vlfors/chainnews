package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.extraction.ArticleForExtraction;

import java.util.Optional;
import java.util.UUID;

/** Reads the immutable article snapshot required by event extraction. */
public interface ArticleForExtractionReader {

    Optional<ArticleForExtraction> findById(UUID articleId);
}
