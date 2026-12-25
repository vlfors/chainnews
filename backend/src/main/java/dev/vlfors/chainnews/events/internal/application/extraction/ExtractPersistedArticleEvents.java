package dev.vlfors.chainnews.events.internal.application.extraction;

import dev.vlfors.chainnews.events.internal.application.port.ArticleForExtractionReader;
import dev.vlfors.chainnews.events.internal.application.port.ArticleProcessingStateStore;
import dev.vlfors.chainnews.events.internal.application.port.ExtractionResultStore;

import java.util.Objects;
import java.util.UUID;

/** Runs extraction for one already persisted article and stores the result. */
public final class ExtractPersistedArticleEvents {

    private final ArticleForExtractionReader articleReader;
    private final ArticleProcessingStateStore articleStates;
    private final ExtractArticleEvents extraction;
    private final ExtractionResultStore results;

    public ExtractPersistedArticleEvents(
            ArticleForExtractionReader articleReader,
            ArticleProcessingStateStore articleStates,
            ExtractArticleEvents extraction,
            ExtractionResultStore results) {
        this.articleReader = Objects.requireNonNull(articleReader);
        this.articleStates = Objects.requireNonNull(articleStates);
        this.extraction = Objects.requireNonNull(extraction);
        this.results = Objects.requireNonNull(results);
    }

    public UUID execute(UUID articleId, UUID extractionRunId) {
        Objects.requireNonNull(articleId, "articleId must not be null");
        Objects.requireNonNull(extractionRunId, "extractionRunId must not be null");
        var article = articleReader
                .findById(articleId)
                .orElseThrow(() -> new ArticleForExtractionNotFoundException(articleId));
        articleStates.markProcessing(articleId);
        var storedRunId = results.save(extractionRunId, extraction.execute(article.forPaidWork(extractionRunId)));
        articleStates.markCompleted(articleId);
        return storedRunId;
    }

    /**
     * Marks the article {@code FAILED} after its extraction request was
     * dead-lettered. It runs outside the rolled-back processing transaction.
     */
    public void markFailed(UUID articleId, String failureCode, int attempts) {
        Objects.requireNonNull(articleId, "articleId must not be null");
        articleStates.markFailed(
                articleId, ExtractionFailureCode.require(failureCode), ExtractionFailureCode.attempts(attempts));
    }

    public void markPaidOutcomeUnknown(UUID articleId) {
        articleStates.markPaidOutcomeUnknown(Objects.requireNonNull(articleId, "articleId must not be null"));
    }

    /**
     * Extracts an already processed article again with the current extractor
     * versions. The article processing state and the superseded run are left
     * unchanged; the new run is linked to the run it replaces.
     */
    public UUID reextract(UUID articleId, UUID extractionRunId, UUID supersededRunId) {
        Objects.requireNonNull(articleId, "articleId must not be null");
        Objects.requireNonNull(extractionRunId, "extractionRunId must not be null");
        Objects.requireNonNull(supersededRunId, "supersededRunId must not be null");
        var article = articleReader
                .findById(articleId)
                .orElseThrow(() -> new ArticleForExtractionNotFoundException(articleId));
        var storedRunId = results.save(extractionRunId, extraction.execute(article.forPaidWork(extractionRunId)));
        if (!storedRunId.equals(supersededRunId)) {
            results.recordSupersession(supersededRunId, storedRunId, extractionRunId);
        }
        return storedRunId;
    }
}
