package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.internal.adapter.messaging.ArticleReextractionRequests;
import dev.vlfors.chainnews.events.internal.adapter.messaging.JdbcArticleReextractionScanner;
import dev.vlfors.chainnews.events.internal.adapter.persistence.JdbcExtractionResultStore;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractedArticleDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReference;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReferenceDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractionResult;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTime;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTimeDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleArgumentDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRolePatchDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleRepairDiagnostics;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractor;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractorMetadata;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Duration;
import java.time.Instant;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(
        properties = {
            "chainnews.events.extraction.enabled=true",
            "chainnews.events.extraction.model=integration-test-extractor",
            "chainnews.events.extraction.messaging.retry-delay=10ms",
            "chainnews.events.extraction.reprocessing.enabled=true",
            "chainnews.events.extraction.reprocessing.initial-delay=1h",
            "chainnews.events.extraction.reextraction-admin.enabled=true",
            "chainnews.events.extraction.reextraction-admin.estimated-cost-per-article-usd=0.01"
        })
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class ArticleReextractionPersistenceIT {

    private static final String CONTENT = "Bitcoin rose 5% on Monday.";
    private static final String TOPIC = "article.reextraction-requested.v1";

    private final JdbcClient jdbcClient;
    private final JdbcExtractionResultStore extractionStore;
    private final JdbcArticleReextractionScanner scanner;
    private final KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private ArticleReextractionRequests reextractionRequests;

    @MockitoBean
    private EventExtractor extractor;

    /** The usage-reporting repair (REL-32) is a default method; a plain mock would answer it with null. */
    @BeforeEach
    void repairWithUsageDelegatesToTheStubbedRepair() {
        Mockito.when(extractor.repairRequiredRolesWithUsage(
                        ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any()))
                .thenCallRealMethod();
    }

    @Autowired
    ArticleReextractionPersistenceIT(
            JdbcClient jdbcClient,
            JdbcExtractionResultStore extractionStore,
            JdbcArticleReextractionScanner scanner,
            KafkaTemplate<String, String> kafkaTemplate) {
        this.jdbcClient = jdbcClient;
        this.extractionStore = extractionStore;
        this.scanner = scanner;
        this.kafkaTemplate = kafkaTemplate;
    }

    @Test
    void reextractsIncompleteArticleOnceAndLinksTheSupersededRun() throws Exception {
        when(extractor.metadata())
                .thenReturn(new EventExtractorMetadata(
                        "reextraction-it-adapter-v2",
                        "reextraction-it-prompt-v2+repair-v1",
                        "reextraction-it-schema-v2+repair-v1",
                        "integration-test-extractor",
                        "reextraction-it-repair-v1"));
        when(extractor.extract(any(), any()))
                .thenReturn(ExtractedArticleDraft.mentionsOnly(List.of(new EventMentionDraft(
                        EventType.MARKET_MOVEMENT,
                        "Bitcoin rose 5%",
                        EventModality.OCCURRED,
                        null,
                        List.of(),
                        MentionedTimeDraft.unknown(),
                        List.of(new EvidenceReferenceDraft("P001"))))));
        when(extractor.repairRequiredRoles(any(), any(), any(), any()))
                .thenReturn(List.of(new RequiredRolePatchDraft(
                        0,
                        List.of(new RequiredRoleArgumentDraft(
                                EventArgumentRole.ASSET, "Bitcoin", "P001", "Bitcoin rose 5%")))));
        var incompleteArticle = UUID.randomUUID();
        var otherArticle = UUID.randomUUID();
        saveArticle(incompleteArticle);
        saveArticle(otherArticle);
        var oldRunId = extractionStore.save(UUID.randomUUID(), oldResult(incompleteArticle));
        var otherRunId = extractionStore.save(UUID.randomUUID(), oldResult(otherArticle));
        var oldMentionId = mentionIds(oldRunId).getFirst();
        saveDeferredDecision(oldMentionId, "MISSING_REQUIRED_IDENTITIES");
        saveDeferredDecision(mentionIds(otherRunId).getFirst(), "UNRESOLVED_CANDIDATE");
        var oldMentionJson = mentionJson(oldRunId);

        scanner.enqueueIncompleteArticles();
        scanner.enqueueIncompleteArticles();

        var jobs = queuedJobs(List.of(incompleteArticle, otherArticle));
        assertThat(jobs)
                .singleElement()
                .satisfies(job -> assertThat(job.articleId()).isEqualTo(incompleteArticle));
        var job = jobs.getFirst();

        publish(job);
        await(() -> supersessions(oldRunId) == 1);
        publish(job);
        TimeUnit.MILLISECONDS.sleep(500);

        verify(extractor, times(1)).extract(any(), any());
        verify(extractor, times(1)).repairRequiredRoles(any(), any(), any(), any());
        assertThat(supersessions(oldRunId)).isEqualTo(1);
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM event_extraction_runs
                        WHERE article_id = :articleId
                        """)
                        .param("articleId", incompleteArticle)
                        .query(Long.class)
                        .single())
                .isEqualTo(2);
        assertThat(mentionJson(oldRunId)).isEqualTo(oldMentionJson);
        assertThat(processingState(incompleteArticle)).isEqualTo("COMPLETED");

        var newRun = jdbcClient
                .sql("""
                        SELECT run.id,
                               run.result -> 'requiredRoleRepair' ->> 'status' AS status,
                               mention.arguments::text AS arguments
                        FROM event_extraction_run_supersessions link
                        JOIN event_extraction_runs run
                          ON run.id = link.superseding_run_id
                        JOIN event_mentions mention
                          ON mention.extraction_run_id = run.id
                        WHERE link.superseded_run_id = :oldRunId
                        """)
                .param("oldRunId", oldRunId)
                .query((row, rowNumber) -> new NewRun(
                        row.getObject("id", UUID.class), row.getString("status"), row.getString("arguments")))
                .single();
        assertThat(newRun.id()).isEqualTo(job.eventId());
        assertThat(newRun.repairStatus()).isEqualTo("APPLIED");
        assertThat(newRun.arguments()).contains("\"ASSET\"", "Bitcoin");
        assertThat(jdbcClient
                        .sql("""
                        SELECT concat_ws('|',
                               repair ->> 'repairVersion',
                               repair ->> 'providerCalls',
                               repair ->> 'acceptedPatches',
                               repair ->> 'rejectedPatches',
                               repair -> 'mentions' -> 0 ->> 'mentionIndex',
                               repair -> 'mentions' -> 0 -> 'requested'
                                      ->> 'missingAllOf',
                               repair -> 'mentions' -> 0 -> 'remaining'
                                      ->> 'missingAllOf')
                        FROM (
                            SELECT result -> 'requiredRoleRepair' AS repair
                            FROM event_extraction_runs
                            WHERE id = :runId
                        ) stored
                        """)
                        .param("runId", newRun.id())
                        .query(String.class)
                        .single())
                .as("repair audit is stored once, after the duplicate delivery")
                .isEqualTo("reextraction-it-repair-v1|1|1|0|0|[\"ASSET\"]|[]");
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM outbox_events
                        WHERE aggregate_type = 'EVENT_MENTION'
                          AND event_type = 'event-mention.resolution-requested'
                          AND correlation_id = :runId
                        """)
                        .param("runId", newRun.id())
                        .query(Long.class)
                        .single())
                .isEqualTo(1);

        scanner.enqueueIncompleteArticles();
        assertThat(queuedJobs(List.of(incompleteArticle, otherArticle))).hasSize(1);
    }

    private ExtractionResult oldResult(UUID articleId) {
        var contentHash = "d".repeat(64);
        var evidence = new EvidenceReference(articleId, contentHash, 0, CONTENT.length(), CONTENT);
        return new ExtractionResult(
                articleId,
                contentHash,
                "segmenter-v1",
                "extractor-v1",
                "prompt-v1",
                "schema-v1",
                "integration-test-extractor",
                List.of(),
                List.of(new EventMention(
                        articleId,
                        contentHash,
                        EventType.MARKET_MOVEMENT,
                        "Bitcoin rose 5%",
                        EventModality.OCCURRED,
                        null,
                        List.of(),
                        MentionedTime.unknown(),
                        List.of(evidence))),
                RequiredRoleRepairDiagnostics.notRequired("repair-v0"));
    }

    @Test
    void adminRequestQueuesNewestOutdatedArticlesOnceAndStopsAtTheBudget() {
        when(extractor.metadata())
                .thenReturn(new EventExtractorMetadata(
                        "admin-reextraction-it-adapter-v3",
                        "admin-reextraction-it-prompt-v4",
                        "admin-reextraction-it-schema-v3",
                        "integration-test-extractor",
                        "admin-reextraction-it-repair-v1"));
        // Far-future publication dates put these articles ahead of other tests' outdated articles.
        var articles = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        for (int index = 0; index < articles.size(); index++) {
            saveArticle(articles.get(index), OffsetDateTime.parse("2099-01-0" + (4 - index) + "T00:00:00Z"));
            extractionStore.save(UUID.randomUUID(), oldResult(articles.get(index)));
        }

        var byLimit = reextractionRequests.request(2, new BigDecimal("1.00"));

        assertThat(byLimit.queued()).isEqualTo(2);
        assertThat(byLimit.stoppedBy()).isEqualTo("ARTICLE_LIMIT");
        assertThat(byLimit.estimatedCostUsd()).isEqualByComparingTo("0.02");
        assertThat(queuedJobs(articles))
                .extracting(QueuedJob::articleId)
                .containsExactlyInAnyOrder(articles.get(0), articles.get(1));

        var byBudget = reextractionRequests.request(10, new BigDecimal("0.015"));

        assertThat(byBudget.queued()).isEqualTo(1);
        assertThat(byBudget.stoppedBy()).isEqualTo("BUDGET");
        assertThat(byBudget.remaining()).isEqualTo(byLimit.remaining() - 1);
        assertThat(queuedJobs(articles))
                .extracting(QueuedJob::articleId)
                .containsExactlyInAnyOrder(articles.get(0), articles.get(1), articles.get(2));

        var again = reextractionRequests.request(1, new BigDecimal("1.00"));

        assertThat(again.queued()).isEqualTo(1);
        assertThat(queuedJobs(articles))
                .extracting(QueuedJob::articleId)
                .as("each article is queued once per extraction fingerprint")
                .containsExactlyInAnyOrderElementsOf(articles);
        assertThatThrownBy(() -> reextractionRequests.request(1, BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void saveArticle(UUID articleId) {
        saveArticle(articleId, OffsetDateTime.parse("2026-10-20T08:00:00Z"));
    }

    private void saveArticle(UUID articleId, OffsetDateTime publishedAt) {
        jdbcClient
                .sql("""
                        INSERT INTO articles (
                            id, article_key, publisher, canonical_url, title,
                            content, content_fingerprint, language,
                            published_at, processing_state
                        )
                        VALUES (
                            :id, :articleKey, 'Reextraction test',
                            :canonicalUrl, 'Bitcoin rises', :content,
                            :contentFingerprint, 'en', :publishedAt,
                            'COMPLETED'
                        )
                        """)
                .param("id", articleId)
                .param("articleKey", hash(articleId, 'a'))
                .param("canonicalUrl", "https://reextraction.test/" + articleId)
                .param("content", CONTENT)
                .param("contentFingerprint", hash(articleId, 'b'))
                .param("publishedAt", publishedAt)
                .update();
    }

    private void saveDeferredDecision(UUID mentionId, String reason) {
        jdbcClient
                .sql("""
                        INSERT INTO event_resolution_decisions (
                            id, mention_id, processing_version, outcome,
                            reason, resolution_policy_version, source_facts,
                            verification_results
                        )
                        VALUES (
                            :id, :mentionId, 'resolution-before-repair',
                            'DEFER_AMBIGUOUS', :reason, 'policy-v1',
                            CAST('{}' AS JSONB), CAST('[]' AS JSONB)
                        )
                        """)
                .param("id", UUID.randomUUID())
                .param("mentionId", mentionId)
                .param("reason", reason)
                .update();
    }

    private List<UUID> mentionIds(UUID runId) {
        return jdbcClient.sql("""
                        SELECT id
                        FROM event_mentions
                        WHERE extraction_run_id = :runId
                        ORDER BY mention_index
                        """).param("runId", runId).query(UUID.class).list();
    }

    private List<String> mentionJson(UUID runId) {
        return jdbcClient.sql("""
                        SELECT row_to_json(mention)::text
                        FROM event_mentions mention
                        WHERE extraction_run_id = :runId
                        ORDER BY mention_index
                        """).param("runId", runId).query(String.class).list();
    }

    private List<QueuedJob> queuedJobs(List<UUID> articleIds) {
        return jdbcClient
                .sql("""
                        SELECT event_id, aggregate_id, payload::text AS payload
                        FROM outbox_events
                        WHERE aggregate_type = 'ARTICLE_EXTRACTION'
                          AND event_type LIKE 'article.reextraction-requested.%'
                          AND aggregate_id IN (:articleIds)
                        """)
                .param("articleIds", articleIds)
                .query((row, rowNumber) -> new QueuedJob(
                        row.getObject("event_id", UUID.class),
                        row.getObject("aggregate_id", UUID.class),
                        row.getString("payload")))
                .list();
    }

    private long supersessions(UUID oldRunId) {
        return jdbcClient.sql("""
                        SELECT COUNT(*)
                        FROM event_extraction_run_supersessions
                        WHERE superseded_run_id = :oldRunId
                        """).param("oldRunId", oldRunId).query(Long.class).single();
    }

    private String processingState(UUID articleId) {
        return jdbcClient
                .sql("SELECT processing_state FROM articles WHERE id = :id")
                .param("id", articleId)
                .query(String.class)
                .single();
    }

    private void publish(QueuedJob job) throws Exception {
        kafkaTemplate.send(TOPIC, job.articleId().toString(), job.payload()).get(15, TimeUnit.SECONDS);
    }

    private static void await(BooleanSupplier condition) throws Exception {
        var deadline = Instant.now().plus(Duration.ofSeconds(30));
        while (Instant.now().isBefore(deadline)) {
            if (condition.getAsBoolean()) {
                return;
            }
            TimeUnit.MILLISECONDS.sleep(100);
        }
        throw new AssertionError("Timed out waiting for re-extraction");
    }

    private static String hash(UUID seed, char prefix) {
        var suffix = seed.toString().replace("-", "");
        return String.valueOf(prefix).repeat(64 - suffix.length()) + suffix;
    }

    private record QueuedJob(UUID eventId, UUID articleId, String payload) {}

    private record NewRun(UUID id, String repairStatus, String arguments) {}
}
