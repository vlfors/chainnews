package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.application.extraction.ArticleForExtraction;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractionFailureCode;
import dev.vlfors.chainnews.events.internal.application.port.ArticleForExtractionReader;
import dev.vlfors.chainnews.events.internal.application.port.ArticleProcessingStateStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcArticleForExtractionStore implements ArticleForExtractionReader, ArticleProcessingStateStore {

    private final JdbcClient jdbcClient;

    JdbcArticleForExtractionStore(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public Optional<ArticleForExtraction> findById(UUID articleId) {
        return jdbcClient
                .sql("""
                        SELECT id, title, published_at, language, content
                        FROM articles
                        WHERE id = :articleId
                        """)
                .param("articleId", articleId)
                .query((row, rowNumber) -> new ArticleForExtraction(
                        row.getObject("id", UUID.class),
                        row.getString("title"),
                        row.getObject("published_at", OffsetDateTime.class).toInstant(),
                        row.getString("language"),
                        row.getString("content")))
                .optional();
    }

    @Override
    public void markProcessing(UUID articleId) {
        updateState(articleId, "PROCESSING");
    }

    @Override
    public void markCompleted(UUID articleId) {
        updateState(articleId, "COMPLETED");
    }

    @Override
    public void markFailed(UUID articleId, String failureCode, int attempts) {
        jdbcClient
                .sql("""
                        UPDATE articles
                        SET processing_state = 'FAILED',
                            extraction_failure_code = :failureCode,
                            extraction_failure_attempts = :attempts
                        WHERE id = :articleId
                          AND processing_state <> 'COMPLETED'
                        """)
                .param("articleId", articleId)
                .param("failureCode", ExtractionFailureCode.require(failureCode))
                .param("attempts", ExtractionFailureCode.attempts(attempts))
                .update();
    }

    @Override
    public void markPaidOutcomeUnknown(UUID articleId) {
        jdbcClient.sql("""
                        UPDATE articles
                        SET processing_state = 'RETRY',
                            extraction_failure_code = 'PROVIDER_OUTCOME_UNKNOWN',
                            extraction_failure_attempts = 1
                        WHERE id = :articleId AND processing_state <> 'COMPLETED'
                        """).param("articleId", articleId).update();
    }

    private void updateState(UUID articleId, String state) {
        var updated = jdbcClient
                .sql("""
                        UPDATE articles
                        SET processing_state = :state,
                            extraction_failure_code = CASE
                                WHEN :state = 'COMPLETED' AND extraction_failure_code = 'PROVIDER_OUTCOME_UNKNOWN'
                                THEN NULL ELSE extraction_failure_code END,
                            extraction_failure_attempts = CASE
                                WHEN :state = 'COMPLETED' AND extraction_failure_code = 'PROVIDER_OUTCOME_UNKNOWN'
                                THEN NULL ELSE extraction_failure_attempts END
                        WHERE id = :articleId
                        """)
                .param("state", state)
                .param("articleId", articleId)
                .update();
        if (updated != 1) {
            throw new IllegalStateException("Article processing state was not updated: " + articleId);
        }
    }
}
