package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.application.port.EventExtractor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Admin operation (stage 6, RC-09): queues re-extraction of stored articles whose latest
 * extraction run used another extraction fingerprint (prompt, schema, ontology, model), newest
 * articles first. One request is bounded by an article count and by a dollar budget priced at a
 * configured per-article estimate; it stops at whichever limit comes first and reports what is
 * left. Each article is queued at most once per fingerprint, like the incomplete-article scanner.
 */
public class ArticleReextractionRequests {
    private static final Logger log = LoggerFactory.getLogger(ArticleReextractionRequests.class);

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final EventExtractionReprocessingProperties reprocessing;
    private final ArticleReextractionAdminProperties admin;
    private final EventExtractor extractor;
    private final Clock clock;

    ArticleReextractionRequests(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            EventExtractionReprocessingProperties reprocessing,
            ArticleReextractionAdminProperties admin,
            EventExtractor extractor,
            Clock clock) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.reprocessing = reprocessing;
        this.admin = admin;
        this.extractor = extractor;
        this.clock = clock;
    }

    /**
     * {@code stoppedBy}: {@code BUDGET} or {@code ARTICLE_LIMIT} when eligible articles were left
     * behind because of that limit, {@code NONE} when every eligible article is queued.
     */
    public record Result(
            UUID extractionFingerprintId,
            int queued,
            int remaining,
            BigDecimal estimatedCostUsd,
            BigDecimal costPerArticleUsd,
            String stoppedBy) {}

    @Transactional
    public Result request(int maxArticles, BigDecimal budgetUsd) {
        Objects.requireNonNull(budgetUsd, "budgetUsd must not be null");
        if (maxArticles < 1 || maxArticles > admin.maxArticlesPerRequest()) {
            throw new IllegalArgumentException("maxArticles must be within [1, " + admin.maxArticlesPerRequest() + "]");
        }
        if (budgetUsd.signum() <= 0) throw new IllegalArgumentException("budgetUsd must be positive");
        var fingerprint = ExtractionFingerprint.current(extractor.metadata());
        var price = admin.estimatedCostPerArticleUsd();
        var affordable = budgetUsd
                .divide(price, 0, RoundingMode.FLOOR)
                .min(BigDecimal.valueOf(maxArticles))
                .intValue();
        var eligible = eligibleCount(fingerprint);
        var queued = 0;
        if (affordable > 0) {
            var now = clock.instant();
            for (var run : outdatedRuns(fingerprint, affordable)) {
                queued += JdbcArticleReextractionScanner.enqueue(
                        jdbcClient, objectMapper, reprocessing.topic(), fingerprint, run.runId(), run.articleId(), now);
            }
        }
        var remaining = Math.max(0, eligible - queued);
        var stoppedBy = remaining == 0
                ? "NONE"
                : BigDecimal.valueOf(maxArticles).multiply(price).compareTo(budgetUsd) > 0 ? "BUDGET" : "ARTICLE_LIMIT";
        var result = new Result(
                fingerprint.id(), queued, remaining, price.multiply(BigDecimal.valueOf(queued)), price, stoppedBy);
        log.info(
                "article re-extraction requested fingerprint={} queued={} remaining={} estimatedCostUsd={} stoppedBy={}",
                result.extractionFingerprintId(),
                queued,
                remaining,
                result.estimatedCostUsd(),
                stoppedBy);
        return result;
    }

    /**
     * REL-68: the same bounded, idempotent re-extraction, refused unless proposition extraction is on,
     * so a legacy prompt is not queued under this command.
     */
    @Transactional
    public Result requestPropositionBackfill(int maxArticles, BigDecimal budgetUsd, boolean propositionsV2) {
        if (!propositionsV2) {
            throw new IllegalStateException("proposition v2 extraction is off");
        }
        var result = request(maxArticles, budgetUsd);
        log.info(
                "proposition re-extraction fingerprint={} queued={} remaining={} estimatedCostUsd={} stoppedBy={}",
                result.extractionFingerprintId(),
                result.queued(),
                result.remaining(),
                result.estimatedCostUsd(),
                result.stoppedBy());
        return result;
    }

    /** Latest run of each article without a run or a queued job for the current fingerprint. */
    private static final String OUTDATED = """
            FROM event_extraction_runs run
            JOIN articles article ON article.id = run.article_id
            WHERE NOT EXISTS (
                SELECT 1 FROM event_extraction_runs newer
                WHERE newer.article_id = run.article_id
                  AND (newer.created_at, newer.id) > (run.created_at, run.id)
            )
              AND NOT EXISTS (
                SELECT 1 FROM event_extraction_runs current
                WHERE current.article_id = run.article_id
                  AND current.segmenter_version = :segmenterVersion
                  AND current.extractor_version = :extractorVersion
                  AND current.prompt_version = :promptVersion
                  AND current.schema_version = :schemaVersion
                  AND current.model = :model
            )
              AND NOT EXISTS (
                SELECT 1 FROM outbox_events queued
                WHERE queued.aggregate_type = :aggregateType
                  AND queued.aggregate_id = run.article_id
                  AND queued.event_type = :eventType
            )
            """;

    private int eligibleCount(ExtractionFingerprint fingerprint) {
        return bind(jdbcClient.sql("SELECT COUNT(*) " + OUTDATED), fingerprint)
                .query(Integer.class)
                .single();
    }

    private List<OutdatedRun> outdatedRuns(ExtractionFingerprint fingerprint, int limit) {
        return bind(jdbcClient.sql("SELECT run.id AS run_id, run.article_id " + OUTDATED + """
                ORDER BY article.published_at DESC, article.id
                LIMIT :limit
                FOR UPDATE OF run SKIP LOCKED
                """), fingerprint)
                .param("limit", limit)
                .query((row, rowNumber) ->
                        new OutdatedRun(row.getObject("run_id", UUID.class), row.getObject("article_id", UUID.class)))
                .list();
    }

    private static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec spec, ExtractionFingerprint fingerprint) {
        return spec.param("segmenterVersion", fingerprint.segmenterVersion())
                .param("extractorVersion", fingerprint.extractorVersion())
                .param("promptVersion", fingerprint.promptVersion())
                .param("schemaVersion", fingerprint.schemaVersion())
                .param("model", fingerprint.model())
                .param("aggregateType", ArticleReextractionRequestedMessage.AGGREGATE_TYPE)
                .param("eventType", ArticleReextractionRequestedMessage.eventType(fingerprint));
    }

    private record OutdatedRun(UUID runId, UUID articleId) {}
}
