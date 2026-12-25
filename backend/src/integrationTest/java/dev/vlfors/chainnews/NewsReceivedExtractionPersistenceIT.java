package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.internal.adapter.llm.EventExtractionResponseDecoder;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractedArticleDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RelationClaimDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReferenceDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTime;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTimeDraft;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractionCallException;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractor;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractorMetadata;
import dev.vlfors.chainnews.events.internal.application.port.ModelTokenUsage;
import dev.vlfors.chainnews.events.internal.application.port.PersistedEventMentionReader;
import dev.vlfors.chainnews.ingestion.internal.adapter.persistence.JdbcIngestionRunStore;
import dev.vlfors.chainnews.ingestion.internal.adapter.persistence.JdbcNewsSourceRepository;
import dev.vlfors.chainnews.ingestion.internal.application.IngestArticle;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleSaveOutcome;
import dev.vlfors.chainnews.ingestion.internal.application.port.FetchedArticle;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceDefinition;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceType;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsArticle;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallOutcomeUnknownException;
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

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(
        properties = {
            "chainnews.events.extraction.enabled=true",
            "chainnews.events.extraction.model=integration-test-extractor",
            "chainnews.events.extraction.messaging.retry-delay=10ms"
        })
@Import({TestcontainersConfiguration.class})
@ActiveProfiles("test")
class NewsReceivedExtractionPersistenceIT {

    private final JdbcNewsSourceRepository sources;
    private final JdbcIngestionRunStore runs;
    private final IngestArticle ingestArticle;
    private final JdbcClient jdbcClient;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final PersistedEventMentionReader mentionReader;

    @Autowired
    private EventExtractionResponseDecoder responseDecoder;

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
    NewsReceivedExtractionPersistenceIT(
            JdbcNewsSourceRepository sources,
            JdbcIngestionRunStore runs,
            IngestArticle ingestArticle,
            JdbcClient jdbcClient,
            KafkaTemplate<String, String> kafkaTemplate,
            PersistedEventMentionReader mentionReader) {
        this.sources = sources;
        this.runs = runs;
        this.ingestArticle = ingestArticle;
        this.jdbcClient = jdbcClient;
        this.kafkaTemplate = kafkaTemplate;
        this.mentionReader = mentionReader;
    }

    @Test
    void consumesCommittedNewsReceivedAndPersistsExtractionOnce() throws Exception {
        when(extractor.metadata())
                .thenReturn(new EventExtractorMetadata(
                        "integration-test-adapter-v1",
                        "integration-test-prompt-v1",
                        "integration-test-schema-v1",
                        "integration-test-extractor",
                        "integration-test-repair-v1"));
        when(extractor.extract(any(), any()))
                .thenReturn(ExtractedArticleDraft.mentionsOnly(List.of(new EventMentionDraft(
                        EventType.ACQUISITION,
                        "Acme acquired Beta",
                        EventModality.OCCURRED,
                        null,
                        List.of(),
                        MentionedTimeDraft.unknown(),
                        List.of(new EvidenceReferenceDraft("P001"))))));
        var suffix = UUID.randomUUID().toString();
        var sourceId = sources.registerAndRequireEnabled(new NewsSourceDefinition(
                "extraction-it-" + suffix, "Extraction integration test", NewsSourceType.GOOGLE_NEWS_RSS));
        var correlationId = UUID.randomUUID();
        var runId = runs.start(sourceId, NewsQuery.us("extraction " + suffix), correlationId);
        var article = new NewsArticle(
                "provider-" + suffix,
                URI.create("https://news.google.test/rss/" + suffix),
                URI.create("https://publisher.test/articles/" + suffix),
                "Acme acquisition",
                "Test Publisher",
                Instant.parse("2026-10-26T10:00:00Z"),
                "Acme acquired Beta.",
                "en");

        assertThat(ingestArticle.execute(sourceId, runId, correlationId, FetchedArticle.withoutPayload(article)))
                .isEqualTo(ArticleSaveOutcome.STORED);
        runs.complete(runId, 1, 1, 0, 0);

        var queued = jdbcClient
                .sql("""
                        SELECT event_id,
                               aggregate_id AS article_id,
                               payload::text AS payload
                        FROM outbox_events
                        WHERE ingestion_run_id = :runId
                          AND event_type = 'news.received'
                        """)
                .param("runId", runId)
                .query((row, rowNumber) -> new QueuedNews(
                        row.getObject("event_id", UUID.class),
                        row.getObject("article_id", UUID.class),
                        row.getString("payload")))
                .single();

        publish(queued);
        await(() -> count("event_extraction_runs", "id", queued.eventId()) == 1);

        assertThat(jdbcClient
                        .sql("""
                        SELECT processing_state
                        FROM articles
                        WHERE id = :articleId
                        """)
                        .param("articleId", queued.articleId())
                        .query(String.class)
                        .single())
                .isEqualTo("COMPLETED");
        assertThat(count("event_mentions", "extraction_run_id", queued.eventId()))
                .isEqualTo(1);
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM outbox_events
                        WHERE aggregate_type = 'EVENT_MENTION'
                          AND event_type = 'event-mention.resolution-requested'
                          AND payload ->> 'articleId' = :articleId
                        """)
                        .param("articleId", queued.articleId().toString())
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM consumer_inbox
                        WHERE consumer_name = 'article-event-extraction-v1'
                          AND event_id = :eventId
                        """)
                        .param("eventId", queued.eventId())
                        .query(Long.class)
                        .single())
                .isEqualTo(1);

        publish(queued);
        TimeUnit.MILLISECONDS.sleep(500);

        assertThat(count("event_extraction_runs", "id", queued.eventId())).isEqualTo(1);
        assertThat(count("event_mentions", "extraction_run_id", queued.eventId()))
                .isEqualTo(1);
    }

    @Test
    void leaseWithAnUnresolvedTimePhraseSurvivesTheNewsReceivedWorkflow() throws Exception {
        var sourceText = "Separately, on the same morning, Hut 8 announced an 18-year, $7.2 billion lease "
                + "with an unnamed developer of frontier AI models, lifting its contracted AI lease value "
                + "to about $35.4 billion.";
        when(extractor.metadata())
                .thenReturn(new EventExtractorMetadata("recorded-shape", "v1", "v1", "offline-extractor", "v1"));
        when(extractor.extract(any(), any())).thenAnswer(call -> responseDecoder.decode("""
                {"eventMentions":[{
                  "key":"M1","rawTypeLabel":"CONTRACT_AWARD","canonicalType":"CONTRACT_AWARD",
                  "statement":"Hut 8 announced an 18-year, $7.2 billion lease","modality":"OCCURRED",
                  "arguments":[{"rawRoleLabel":"AWARDER","canonicalRole":"AWARDER","value":"Hut 8","segmentId":"P001"},
                    {"rawRoleLabel":"RECIPIENT","canonicalRole":"RECIPIENT","value":"unnamed developer","segmentId":"P001"}],
                  "time":{"expression":"on the same morning","kind":"UNKNOWN","granularity":"UNKNOWN",
                          "start":null,"end":null,"segmentId":"P001"},
                  "evidence":[{"segmentId":"P001"}]
                }]}
                """));
        var queued = storeArticle(UUID.randomUUID().toString(), "Hut 8 AI lease", sourceText);

        publish(queued);
        await(() -> count("event_mentions", "extraction_run_id", queued.eventId()) == 1);

        var mentionId = jdbcClient
                .sql("SELECT id FROM event_mentions WHERE extraction_run_id=:runId")
                .param("runId", queued.eventId())
                .query(UUID.class)
                .single();
        var persisted = mentionReader.findById(mentionId).orElseThrow().mention();
        assertThat(persisted.statement()).isEqualTo("Hut 8 announced an 18-year, $7.2 billion lease");
        assertThat(persisted.type()).isEqualTo(EventType.CONTRACT_AWARD);
        assertThat(persisted.time()).isEqualTo(MentionedTime.unknown());
        assertThat(processingState(queued.articleId())).isEqualTo("COMPLETED");
        assertThat(jdbcClient.sql("""
                SELECT count(*) FROM outbox_events
                WHERE event_type='event-mention.resolution-requested' AND aggregate_id=:id
                """).param("id", mentionId).query(Long.class).single())
                .isOne();
    }

    @Test
    void storesRelationClaimsWithTheirMentionsInOneRun() throws Exception {
        when(extractor.metadata())
                .thenReturn(new EventExtractorMetadata(
                        "integration-test-adapter-v1",
                        "integration-test-prompt-v1",
                        "integration-test-schema-v1",
                        "integration-test-extractor",
                        "integration-test-repair-v1"));
        when(extractor.extract(any(), any()))
                .thenReturn(new ExtractedArticleDraft(
                        List.of(mention("Acme acquired Beta"), mention("Beta shares jumped")),
                        List.of(
                                new RelationClaimDraft(
                                        "E1",
                                        "E2",
                                        0,
                                        1,
                                        "EXPLICIT",
                                        "acquired",
                                        "AUTHOR",
                                        null,
                                        false,
                                        false,
                                        null,
                                        List.of(new RelationClaimDraft.RelationClaimEvidenceDraft(
                                                "P001", "Acme acquired Beta"))),
                                new RelationClaimDraft(
                                        "E1",
                                        "E9",
                                        0,
                                        null,
                                        "EXPLICIT",
                                        "acquired",
                                        "AUTHOR",
                                        null,
                                        false,
                                        false,
                                        null,
                                        List.of())),
                        new ModelTokenUsage(900, 150, null)));
        var queued = storeArticle(UUID.randomUUID().toString());

        publish(queued);
        await(() -> count("event_extraction_runs", "id", queued.eventId()) == 1);

        var claim = jdbcClient
                .sql("""
                        SELECT cause.statement || ' -> ' || effect.statement || ' ' || c.kind
                        FROM event_relation_claims c
                        JOIN event_mentions cause ON cause.id = c.cause_mention_id
                        JOIN event_mentions effect ON effect.id = c.effect_mention_id
                        WHERE c.extraction_run_id = :runId
                        """)
                .param("runId", queued.eventId())
                .query(String.class)
                .list();
        assertThat(claim).containsExactly("Acme acquired Beta -> Beta shares jumped EXPLICIT");
        assertThat(jdbcClient
                        .sql("""
                        SELECT input_tokens || '/' || output_tokens || '/' || coalesce(cached_input_tokens::text, '-')
                               || '/' || model_calls
                        FROM event_extraction_runs WHERE id = :runId
                        """)
                        .param("runId", queued.eventId())
                        .query(String.class)
                        .single())
                .as("provider usage is stored; the mentions lack required roles, so a repair call (no usage "
                        + "reported) was made too (REL-32)")
                .isEqualTo("900/150/-/2");
        var restatedByStatement = new HashMap<String, Boolean>();
        jdbcClient
                .sql("SELECT id FROM event_mentions WHERE extraction_run_id = :runId")
                .param("runId", queued.eventId())
                .query(UUID.class)
                .list()
                .forEach(id -> mentionReader
                        .findById(id)
                        .ifPresent(m -> restatedByStatement.put(m.mention().statement(), m.restatedCause())));
        assertThat(restatedByStatement)
                .containsEntry("Acme acquired Beta", true)
                .containsEntry("Beta shares jumped", false);
        assertThat(jdbcClient
                        .sql("""
                        SELECT result -> 'rejectedRelationClaims' -> 0 ->> 'reason'
                        FROM event_extraction_runs
                        WHERE id = :runId
                        """)
                        .param("runId", queued.eventId())
                        .query(String.class)
                        .single())
                .isEqualTo("UNKNOWN_MENTION_KEY");
    }

    private static EventMentionDraft mention(String statement) {
        return new EventMentionDraft(
                EventType.ACQUISITION,
                statement,
                EventModality.OCCURRED,
                null,
                List.of(),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")));
    }

    @Test
    void deadLetteredArticleIsMarkedFailedWithoutPartialResult() throws Exception {
        when(extractor.metadata())
                .thenReturn(new EventExtractorMetadata(
                        "integration-test-adapter-v1",
                        "integration-test-prompt-v1",
                        "integration-test-schema-v1",
                        "integration-test-extractor",
                        "integration-test-repair-v1"));
        when(extractor.extract(any(), any())).thenThrow(new IllegalArgumentException("unusable extractor response"));
        var queued = storeArticle(UUID.randomUUID().toString());

        publish(queued);
        await(() -> "FAILED".equals(processingState(queued.articleId())));

        assertThat(count("event_extraction_runs", "id", queued.eventId())).isZero();
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM consumer_inbox
                        WHERE event_id = :eventId
                        """)
                        .param("eventId", queued.eventId())
                        .query(Long.class)
                        .single())
                .isZero();
    }

    @Test
    void defersUnknownPaidExtractionAndCommitsInboxWithoutPartialResult() throws Exception {
        when(extractor.metadata())
                .thenReturn(new EventExtractorMetadata(
                        "integration-test-adapter-v1",
                        "integration-test-prompt-v1",
                        "integration-test-schema-v1",
                        "integration-test-extractor",
                        "integration-test-repair-v1"));
        when(extractor.extract(any(), any()))
                .thenThrow(new PaidCallOutcomeUnknownException("OPENAIINVALIDDATAEXCEPTION", null));
        var queued = storeArticle(UUID.randomUUID().toString());

        publish(queued);
        await(() -> "RETRY".equals(processingState(queued.articleId())));
        publish(queued);

        assertThat(jdbcClient
                        .sql("""
                        SELECT extraction_failure_code || '/' || extraction_failure_attempts
                        FROM articles WHERE id=:id
                        """)
                        .param("id", queued.articleId())
                        .query(String.class)
                        .single())
                .isEqualTo("PROVIDER_OUTCOME_UNKNOWN/1");
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*) FROM consumer_inbox
                        WHERE consumer_name = 'article-event-extraction-v1' AND event_id = :eventId
                        """)
                        .param("eventId", queued.eventId())
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        assertThat(count("event_extraction_runs", "id", queued.eventId())).isZero();
        verify(extractor, Mockito.after(500).times(1)).extract(any(), any());
    }

    /**
     * A model call that keeps failing is retried up to the attempt limit and then marks the article
     * FAILED. Before the dead-letter recoverer existed such articles stayed NEW with no trace.
     */
    @Test
    void articleWhoseModelCallKeepsFailingEndsFailedAfterRetries() throws Exception {
        when(extractor.metadata())
                .thenReturn(new EventExtractorMetadata(
                        "integration-test-adapter-v1",
                        "integration-test-prompt-v1",
                        "integration-test-schema-v1",
                        "integration-test-extractor",
                        "integration-test-repair-v1"));
        when(extractor.extract(any(), any()))
                .thenThrow(new EventExtractionCallException(new IllegalStateException("provider timeout")));
        var queued = storeArticle(UUID.randomUUID().toString());

        publish(queued);
        await(() -> "FAILED".equals(processingState(queued.articleId())));

        verify(extractor, times(10)).extract(any(), any());
        assertThat(count("event_extraction_runs", "id", queued.eventId())).isZero();
        assertThat(jdbcClient
                        .sql("SELECT COUNT(*) FROM consumer_inbox WHERE event_id = :eventId")
                        .param("eventId", queued.eventId())
                        .query(Long.class)
                        .single())
                .isZero();
    }

    private QueuedNews storeArticle(String suffix) {
        return storeArticle(suffix, "Acme acquisition", "Acme acquired Beta.");
    }

    private QueuedNews storeArticle(String suffix, String title, String content) {
        var sourceId = sources.registerAndRequireEnabled(new NewsSourceDefinition(
                "extraction-it-" + suffix, "Extraction integration test", NewsSourceType.GOOGLE_NEWS_RSS));
        var correlationId = UUID.randomUUID();
        var runId = runs.start(sourceId, NewsQuery.us("extraction " + suffix), correlationId);
        var article = new NewsArticle(
                "provider-" + suffix,
                URI.create("https://news.google.test/rss/" + suffix),
                URI.create("https://publisher.test/articles/" + suffix),
                title,
                "Test Publisher",
                Instant.parse("2026-10-26T10:00:00Z"),
                content,
                "en");
        ingestArticle.execute(sourceId, runId, correlationId, FetchedArticle.withoutPayload(article));
        runs.complete(runId, 1, 1, 0, 0);
        return jdbcClient
                .sql("""
                        SELECT event_id,
                               aggregate_id AS article_id,
                               payload::text AS payload
                        FROM outbox_events
                        WHERE ingestion_run_id = :runId
                          AND event_type = 'news.received'
                        """)
                .param("runId", runId)
                .query((row, rowNumber) -> new QueuedNews(
                        row.getObject("event_id", UUID.class),
                        row.getObject("article_id", UUID.class),
                        row.getString("payload")))
                .single();
    }

    private String processingState(UUID articleId) {
        return jdbcClient
                .sql("SELECT processing_state FROM articles WHERE id = :id")
                .param("id", articleId)
                .query(String.class)
                .single();
    }

    private void publish(QueuedNews queued) throws Exception {
        kafkaTemplate
                .send("news.received", queued.articleId().toString(), queued.payload())
                .get(15, TimeUnit.SECONDS);
    }

    private long count(String table, String column, UUID value) {
        if (!(table.equals("event_extraction_runs") || table.equals("event_mentions"))) {
            throw new IllegalArgumentException("Unsupported table: " + table);
        }
        if (!(column.equals("id") || column.equals("extraction_run_id"))) {
            throw new IllegalArgumentException("Unsupported column: " + column);
        }
        return jdbcClient
                .sql("SELECT COUNT(*) FROM " + table + " WHERE " + column + " = :value")
                .param("value", value)
                .query(Long.class)
                .single();
    }

    private static void await(BooleanSupplier condition) throws Exception {
        var deadline = Instant.now().plus(Duration.ofSeconds(20));
        while (Instant.now().isBefore(deadline)) {
            if (condition.getAsBoolean()) {
                return;
            }
            TimeUnit.MILLISECONDS.sleep(100);
        }
        throw new AssertionError("Timed out waiting for extraction result");
    }

    private record QueuedNews(UUID eventId, UUID articleId, String payload) {}
}
