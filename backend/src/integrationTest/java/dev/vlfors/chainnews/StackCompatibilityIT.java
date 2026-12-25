package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.internal.application.ConsumedEvent;
import dev.vlfors.chainnews.events.internal.application.IdempotentEventProcessor;
import dev.vlfors.chainnews.ingestion.internal.adapter.outbox.KafkaOutboxPublisher;
import dev.vlfors.chainnews.ingestion.internal.adapter.persistence.JdbcIngestionCheckpointStore;
import dev.vlfors.chainnews.ingestion.internal.adapter.persistence.JdbcIngestionFailureStore;
import dev.vlfors.chainnews.ingestion.internal.adapter.persistence.JdbcIngestionRunStore;
import dev.vlfors.chainnews.ingestion.internal.adapter.persistence.JdbcNewsSourceRepository;
import dev.vlfors.chainnews.ingestion.internal.application.ArticleIdentityConflictException;
import dev.vlfors.chainnews.ingestion.internal.application.IngestArticle;
import dev.vlfors.chainnews.ingestion.internal.application.IngestionAlreadyRunningException;
import dev.vlfors.chainnews.ingestion.internal.application.RequeueDeadOutboxEvent;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleSaveOutcome;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleUrlIdentity;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleUrlIdentityKind;
import dev.vlfors.chainnews.ingestion.internal.application.port.FetchedArticle;
import dev.vlfors.chainnews.ingestion.internal.application.port.IngestionFailureDecision;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchFailure;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchFailureType;
import dev.vlfors.chainnews.ingestion.internal.application.port.SourcePayload;
import dev.vlfors.chainnews.ingestion.internal.application.port.SourcePayloadKind;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceDefinition;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceType;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsArticle;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import io.micrometer.core.instrument.MeterRegistry;
import org.neo4j.driver.Driver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class StackCompatibilityIT {

    @Autowired
    DataSource dataSource;

    @Autowired
    Driver neo4jDriver;

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    KafkaOutboxPublisher outboxPublisher;

    @Autowired
    ConsumerFactory<String, String> consumerFactory;

    @Autowired
    MockMvc mockMvc;

    @Autowired
    IngestArticle ingestArticle;

    @Autowired
    RequeueDeadOutboxEvent requeueDeadOutboxEvent;

    @Autowired
    IdempotentEventProcessor idempotentEventProcessor;

    @Autowired
    MeterRegistry meterRegistry;

    @Autowired
    JdbcIngestionRunStore ingestionRunStore;

    @Autowired
    JdbcIngestionCheckpointStore ingestionCheckpointStore;

    @Autowired
    JdbcIngestionFailureStore ingestionFailureStore;

    @Autowired
    JdbcNewsSourceRepository newsSourceRepository;

    @Autowired
    JdbcClient jdbcClient;

    @Test
    void javaRuntimeIs25AndSpringBootIs4() {
        assertThat(Runtime.version().feature()).isEqualTo(25);
        assertThat(SpringBootVersion.getVersion()).startsWith("4.1.");
    }

    @Test
    void postgresAcceptsQueries() throws Exception {
        try (var connection = dataSource.getConnection();
                var statement = connection.prepareStatement("SELECT current_setting('server_version')");
                var resultSet = statement.executeQuery()) {
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1)).startsWith("17");
        }
    }

    @Test
    void neo4jCommunityAcceptsCypher() {
        try (var session = neo4jDriver.session()) {
            int value = session.run("RETURN 1 AS n").single().get("n").asInt();
            assertThat(value).isEqualTo(1);
        }
    }

    @Test
    void kafkaPublishesAndConsumes() throws Exception {
        String topic = "stack.validation";
        String payload = "ping-" + UUID.randomUUID();
        kafkaTemplate.send(topic, "key", payload).get(15, TimeUnit.SECONDS);

        try (Consumer<String, String> consumer = consumerFactory.createConsumer("stack-it", "it")) {
            consumer.subscribe(List.of(topic));
            ConsumerRecords<String, String> records = consumer.poll(Duration.ofSeconds(15));
            assertThat(records).isNotEmpty();
            assertThat(records.records(topic))
                    .extracting(record -> record.value())
                    .contains(payload);
        }
    }

    @Test
    void transactionalOutboxPublishesCommittedNewsReceived() {
        String testId = UUID.randomUUID().toString();
        var sourceId = newsSourceRepository.registerAndRequireEnabled(source("outbox-" + testId));
        var correlationId = UUID.randomUUID();
        var runId = ingestionRunStore.start(sourceId, NewsQuery.us("outbox integration " + testId), correlationId);

        assertThat(ingestArticle.execute(
                        sourceId,
                        runId,
                        correlationId,
                        FetchedArticle.withoutPayload(article(testId, "outbox-story", "Reuters"))))
                .isEqualTo(ArticleSaveOutcome.STORED);
        ingestionRunStore.complete(runId, 1, 1, 0, 0);

        var eventId =
                jdbcClient.sql("""
                        SELECT event_id
                        FROM outbox_events
                        WHERE ingestion_run_id = :runId
                        """).param("runId", runId).query(UUID.class).single();

        try (Consumer<String, String> consumer = consumerFactory.createConsumer("outbox-it-" + testId, "it")) {
            consumer.subscribe(List.of("news.received"));

            assertThat(outboxPublisher.publishAvailable()).isGreaterThanOrEqualTo(1);

            ConsumerRecords<String, String> records = consumer.poll(Duration.ofSeconds(15));
            assertThat(records.records("news.received")).anySatisfy(record -> {
                assertThat(record.value()).contains(eventId.toString());
                assertThat(record.value()).contains(correlationId.toString());
                assertThat(record.value()).contains("\"schemaVersion\": 1");
            });
        }

        var status = jdbcClient
                .sql("""
                        SELECT status
                        FROM outbox_events
                        WHERE event_id = :eventId
                        """)
                .param("eventId", eventId)
                .query(String.class)
                .single();
        assertThat(status).isEqualTo("PUBLISHED");
    }

    @Test
    void deadOutboxEventCanBeRequeuedByExactIdWithAudit() {
        String testId = UUID.randomUUID().toString();
        var sourceId = newsSourceRepository.registerAndRequireEnabled(source("requeue-" + testId));
        var correlationId = UUID.randomUUID();
        var runId = ingestionRunStore.start(sourceId, NewsQuery.us("requeue integration " + testId), correlationId);
        ingestArticle.execute(
                sourceId,
                runId,
                correlationId,
                FetchedArticle.withoutPayload(article(testId, "dead-story", "Reuters")));
        var eventId =
                jdbcClient.sql("""
                        SELECT event_id FROM outbox_events WHERE ingestion_run_id = :runId
                        """).param("runId", runId).query(UUID.class).single();
        jdbcClient.sql("""
                        UPDATE outbox_events
                        SET status = 'DEAD',
                            attempt_count = 10,
                            last_error = 'broker unavailable',
                            created_at = created_at - INTERVAL '1 day'
                        WHERE event_id = :eventId
                        """).param("eventId", eventId).update();

        assertThat(requeueDeadOutboxEvent.execute(eventId).name()).isEqualTo("REQUEUED");

        var audit = jdbcClient
                .sql("""
                        SELECT status, attempt_count, requeue_count, last_requeued_at IS NOT NULL
                        FROM outbox_events
                        WHERE event_id = :eventId
                        """)
                .param("eventId", eventId)
                .query((row, number) -> List.of(row.getString(1), row.getInt(2), row.getInt(3), row.getBoolean(4)))
                .single();
        assertThat(audit).containsExactly("PENDING", 0, 1, true);

        // Latency restarts at requeue: the day spent in DEAD must not reach the timer.
        var latencyTimer = meterRegistry.get("outbox.publish.latency").timer();
        var latencyCountBefore = latencyTimer.count();
        var latencyTotalBefore = latencyTimer.totalTime(TimeUnit.NANOSECONDS);
        assertThat(outboxPublisher.publishAvailable()).isGreaterThanOrEqualTo(1);
        var publication = jdbcClient
                .sql("""
                        SELECT status, last_requeued_at, published_at
                        FROM outbox_events
                        WHERE event_id = :eventId
                        """)
                .param("eventId", eventId)
                .query((row, number) -> new Object[] {
                    row.getString("status"),
                    row.getObject("last_requeued_at", OffsetDateTime.class).toInstant(),
                    row.getObject("published_at", OffsetDateTime.class).toInstant()
                })
                .single();

        assertThat(publication[0]).isEqualTo("PUBLISHED");
        var requeuePublicationLatency = Duration.between((Instant) publication[1], (Instant) publication[2]);
        assertThat(requeuePublicationLatency)
                .isGreaterThanOrEqualTo(Duration.ZERO)
                .isLessThan(Duration.ofHours(1));
        assertThat(latencyTimer.count()).isGreaterThan(latencyCountBefore);
        assertThat(latencyTimer.totalTime(TimeUnit.NANOSECONDS)).isGreaterThan(latencyTotalBefore);
        assertThat(latencyTimer.max(TimeUnit.HOURS)).isLessThan(1);
    }

    @Test
    void consumerInboxRollsBackFailuresAndSuppressesDuplicateSideEffects() {
        var event = new ConsumedEvent("event-extractor-v1", UUID.randomUUID(), "news.received");

        assertThatThrownBy(() -> idempotentEventProcessor.process(event, () -> {
                    throw new IllegalStateException("extraction failed");
                }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(inboxCount(event.eventId())).isZero();

        var sideEffects = new AtomicInteger();
        assertThat(idempotentEventProcessor.process(event, sideEffects::incrementAndGet))
                .isTrue();
        assertThat(idempotentEventProcessor.process(event, sideEffects::incrementAndGet))
                .isFalse();
        assertThat(sideEffects).hasValue(1);
        assertThat(inboxCount(event.eventId())).isEqualTo(1);
    }

    @Test
    void committedArticleIncrementsIngestionMetric() {
        var before = meterRegistry.counter("articles.ingested").count();
        String testId = UUID.randomUUID().toString();
        var sourceId = newsSourceRepository.registerAndRequireEnabled(source("metric-" + testId));
        var runId = ingestionRunStore.start(sourceId, NewsQuery.us("metric integration " + testId), UUID.randomUUID());

        ingestArticle.execute(
                sourceId,
                runId,
                UUID.randomUUID(),
                FetchedArticle.withoutPayload(article(testId, "metric-story", "Reuters")));

        assertThat(meterRegistry.counter("articles.ingested").count()).isEqualTo(before + 1);
    }

    private long inboxCount(UUID eventId) {
        return jdbcClient
                .sql("SELECT COUNT(*) FROM consumer_inbox WHERE event_id = :eventId")
                .param("eventId", eventId)
                .query(Long.class)
                .single();
    }

    @Test
    void stackEndpointReportsRuntime() throws Exception {
        mockMvc.perform(get("/api/v1/stack"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.application").value("chainnews"))
                .andExpect(jsonPath("$.springBoot").value(startsWith("4.1.")))
                .andExpect(jsonPath("$.javaRuntime").value(containsString("25")));
    }

    @Test
    void onlyOneRunPerSourceMayBeRunningAcrossInstancesAndStaleRunsAreRecovered() {
        var query = NewsQuery.us("integration test");
        var sourceId = newsSourceRepository.registerAndRequireEnabled(source("single-run-" + UUID.randomUUID()));
        var otherSourceId = newsSourceRepository.registerAndRequireEnabled(source("single-run-" + UUID.randomUUID()));

        var running = ingestionRunStore.start(sourceId, query, UUID.randomUUID());
        assertThatThrownBy(() -> ingestionRunStore.start(sourceId, query, UUID.randomUUID()))
                .as("a second instance cannot start the same source")
                .isInstanceOf(IngestionAlreadyRunningException.class);
        var parallel = ingestionRunStore.start(otherSourceId, query, UUID.randomUUID());
        ingestionRunStore.complete(running, 0, 0, 0, 0);
        var next = ingestionRunStore.start(sourceId, query, UUID.randomUUID());

        // Simulate a crash: the run stays RUNNING far beyond the stale timeout.
        jdbcClient
                .sql("UPDATE ingestion_runs SET started_at = now() - INTERVAL '3 hours' WHERE id IN (:a, :b)")
                .param("a", next)
                .param("b", parallel)
                .update();
        var afterCrash = ingestionRunStore.start(sourceId, query, UUID.randomUUID());
        ingestionRunStore.recoverStaleRunsOnStartup();

        assertThat(jdbcClient
                        .sql("""
                SELECT status || ':' || coalesce(error_code, '-') FROM ingestion_runs WHERE id IN (:next, :parallel, :after)
                ORDER BY CASE id WHEN :next THEN 1 WHEN :parallel THEN 2 ELSE 3 END
                """)
                        .param("next", next)
                        .param("parallel", parallel)
                        .param("after", afterCrash)
                        .query(String.class)
                        .list())
                .containsExactly("FAILED:STALE_RUN_RECOVERED", "FAILED:STALE_RUN_RECOVERED", "RUNNING:-");
        ingestionRunStore.complete(afterCrash, 0, 0, 0, 0);
    }

    @Test
    void postgresTreatsVerifiedCanonicalFromTwoAdaptersAsDuplicate() {
        String testId = UUID.randomUUID().toString();
        var query = NewsQuery.us("integration test");
        var firstSourceId = newsSourceRepository.registerAndRequireEnabled(
                source("google-source-" + testId, NewsSourceType.GOOGLE_NEWS_RSS));
        var secondSourceId = newsSourceRepository.registerAndRequireEnabled(
                source("gnews-source-" + testId, NewsSourceType.GNEWS_API));
        var firstCorrelationId = UUID.randomUUID();
        var secondCorrelationId = UUID.randomUUID();
        var firstRunId = ingestionRunStore.start(firstSourceId, query, firstCorrelationId);
        var secondRunId = ingestionRunStore.start(secondSourceId, query, secondCorrelationId);
        var first = article(testId, "same-story", "Reuters");
        var samePublicationFromAnotherSource = article(testId, "same-story", "Reuters");

        assertThat(ingestArticle.execute(
                        firstSourceId,
                        firstRunId,
                        firstCorrelationId,
                        fetchedArticleWithIdentity(first, ArticleUrlIdentityKind.VERIFIED_CANONICAL)))
                .isEqualTo(ArticleSaveOutcome.STORED);
        assertThat(ingestArticle.execute(
                        secondSourceId,
                        secondRunId,
                        secondCorrelationId,
                        fetchedArticleWithIdentity(
                                samePublicationFromAnotherSource, ArticleUrlIdentityKind.VERIFIED_CANONICAL)))
                .isEqualTo(ArticleSaveOutcome.DUPLICATE);
        ingestionRunStore.complete(firstRunId, 1, 1, 0, 0);
        ingestionRunStore.complete(secondRunId, 1, 0, 1, 0);

        var articleCount = jdbcClient
                .sql("""
                        SELECT COUNT(*)
                        FROM articles
                        WHERE canonical_url LIKE :urlPrefix
                        """)
                .param("urlPrefix", "https://publisher.test/" + testId + "/%")
                .query(Long.class)
                .single();
        var deliveryCount = jdbcClient
                .sql("""
                        SELECT COUNT(*)
                        FROM article_deliveries
                        WHERE ingestion_run_id IN (:firstRunId, :secondRunId)
                        """)
                .param("firstRunId", firstRunId)
                .param("secondRunId", secondRunId)
                .query(Long.class)
                .single();
        var outboxCount = jdbcClient
                .sql("""
                        SELECT COUNT(*)
                        FROM outbox_events
                        WHERE ingestion_run_id IN (:firstRunId, :secondRunId)
                          AND event_type = 'news.received'
                          AND status = 'PENDING'
                          AND payload ->> 'correlationId' = correlation_id::text
                          AND payload ->> 'schemaVersion' = '1'
                        """)
                .param("firstRunId", firstRunId)
                .param("secondRunId", secondRunId)
                .query(Long.class)
                .single();
        var identityKind = jdbcClient
                .sql("""
                        SELECT identity_kind
                        FROM article_url_identities
                        WHERE normalized_url = :canonicalUrl
                        """)
                .param("canonicalUrl", first.canonicalUrl().toASCIIString())
                .query(String.class)
                .single();

        assertThat(articleCount).isEqualTo(1);
        assertThat(deliveryCount).isEqualTo(2);
        assertThat(outboxCount).isEqualTo(1);
        assertThat(identityKind).isEqualTo("VERIFIED_CANONICAL");
    }

    @Test
    void postgresKeepsSameContentFromDifferentPublishersAsSeparateArticles() {
        String testId = UUID.randomUUID().toString();
        var sourceId = newsSourceRepository.registerAndRequireEnabled(source("same-content-" + testId));
        var correlationId = UUID.randomUUID();
        var runId = ingestionRunStore.start(sourceId, NewsQuery.us("same content " + testId), correlationId);

        assertThat(ingestArticle.execute(
                        sourceId,
                        runId,
                        correlationId,
                        FetchedArticle.withoutPayload(article(testId, "reuters-story", "Reuters"))))
                .isEqualTo(ArticleSaveOutcome.STORED);
        assertThat(ingestArticle.execute(
                        sourceId,
                        runId,
                        correlationId,
                        FetchedArticle.withoutPayload(article(testId, "ap-story", "Associated Press"))))
                .isEqualTo(ArticleSaveOutcome.STORED);
        ingestionRunStore.complete(runId, 2, 2, 0, 0);

        var row = jdbcClient
                .sql("""
                        SELECT COUNT(*) AS article_count,
                               COUNT(DISTINCT content_fingerprint) AS fingerprint_count
                        FROM articles
                        WHERE canonical_url LIKE :urlPrefix
                        """)
                .param("urlPrefix", "https://publisher.test/" + testId + "/%")
                .query((resultSet, rowNumber) ->
                        new long[] {resultSet.getLong("article_count"), resultSet.getLong("fingerprint_count")})
                .single();
        assertThat(row[0]).isEqualTo(2);
        assertThat(row[1]).isEqualTo(1);
    }

    @Test
    void postgresKeepsDifferentArticlesAboutTheSameEvent() {
        String testId = UUID.randomUUID().toString();
        var sourceId = newsSourceRepository.registerAndRequireEnabled(source("same-event-" + testId));
        var correlationId = UUID.randomUUID();
        var runId =
                ingestionRunStore.start(sourceId, NewsQuery.us("Federal Reserve decision " + testId), correlationId);
        var decisionArticle = article(
                "decision-" + testId,
                URI.create("https://reuters.test/" + testId + "/fed-decision"),
                "Reuters",
                "Federal Reserve cuts rates by 25 basis points",
                "The Federal Reserve lowered its benchmark rate after the meeting.");
        var reactionArticle = article(
                "reaction-" + testId,
                URI.create("https://ap.test/" + testId + "/market-reaction"),
                "Associated Press",
                "Markets rally after Federal Reserve rate decision",
                "US stocks climbed as investors assessed the central bank decision.");

        assertThat(ingestArticle.execute(
                        sourceId, runId, correlationId, FetchedArticle.withoutPayload(decisionArticle)))
                .isEqualTo(ArticleSaveOutcome.STORED);
        assertThat(ingestArticle.execute(
                        sourceId, runId, correlationId, FetchedArticle.withoutPayload(reactionArticle)))
                .isEqualTo(ArticleSaveOutcome.STORED);
        ingestionRunStore.complete(runId, 2, 2, 0, 0);

        var articleCount =
                jdbcClient.sql("""
                        SELECT COUNT(*)
                        FROM articles
                        WHERE id IN (
                            SELECT article_id
                            FROM article_deliveries
                            WHERE ingestion_run_id = :runId
                        )
                        """).param("runId", runId).query(Long.class).single();
        assertThat(articleCount).isEqualTo(2);
    }

    @Test
    void postgresUsesProviderIdentityAndStoresCompressedPayloadForEachDelivery() {
        String testId = UUID.randomUUID().toString();
        var sourceId = newsSourceRepository.registerAndRequireEnabled(source("payload-" + testId));
        var correlationId = UUID.randomUUID();
        var runId = ingestionRunStore.start(sourceId, NewsQuery.us("payload integration " + testId), correlationId);
        var firstUrl = URI.create("https://publisher.test/" + testId + "/first");
        var redirectedUrl = URI.create("https://publisher.test/" + testId + "/redirected");
        var firstJson = ("{\"id\":\"stable-" + testId + "\",\"sequence\":1}").getBytes(StandardCharsets.UTF_8);
        var secondJson = ("{\"id\":\"stable-" + testId + "\",\"sequence\":2}").getBytes(StandardCharsets.UTF_8);

        assertThat(ingestArticle.execute(
                        sourceId, runId, correlationId, fetchedArticle("stable-" + testId, firstUrl, firstJson)))
                .isEqualTo(ArticleSaveOutcome.STORED);
        assertThat(ingestArticle.execute(
                        sourceId, runId, correlationId, fetchedArticle("stable-" + testId, redirectedUrl, secondJson)))
                .isEqualTo(ArticleSaveOutcome.DUPLICATE);
        ingestionRunStore.complete(runId, 2, 1, 1, 0);

        var rows = jdbcClient
                .sql("""
                        SELECT
                            payload.payload_kind,
                            payload.media_type,
                            payload.compression,
                            payload.payload,
                            payload.uncompressed_size,
                            payload.payload_fingerprint
                        FROM article_source_payloads AS payload
                        JOIN article_deliveries AS delivery
                          ON delivery.id = payload.article_delivery_id
                        WHERE delivery.ingestion_run_id = :runId
                        ORDER BY payload.final_url
                        """)
                .param("runId", runId)
                .query((resultSet, rowNumber) -> new RawPayloadRow(
                        resultSet.getString("payload_kind"),
                        resultSet.getString("media_type"),
                        resultSet.getString("compression"),
                        resultSet.getBytes("payload"),
                        resultSet.getInt("uncompressed_size"),
                        resultSet.getString("payload_fingerprint")))
                .list();

        assertThat(rows).hasSize(2);
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.kind()).isEqualTo("GNEWS_ARTICLE_JSON");
            assertThat(row.mediaType()).isEqualTo("application/json");
            assertThat(row.compression()).isEqualTo("GZIP");
            assertThat(row.fingerprint()).matches("[0-9a-f]{64}");
        });
        assertThat(unzip(rows.get(0).payload())).isEqualTo(firstJson);
        assertThat(rows.get(0).uncompressedSize()).isEqualTo(firstJson.length);
        assertThat(unzip(rows.get(1).payload())).isEqualTo(secondJson);
        assertThat(rows.get(1).uncompressedSize()).isEqualTo(secondJson.length);
    }

    @Test
    void postgresRejectsConflictingCanonicalAndProviderIdentity() {
        String testId = UUID.randomUUID().toString();
        var sourceId = newsSourceRepository.registerAndRequireEnabled(source("identity-conflict-" + testId));
        var correlationId = UUID.randomUUID();
        var runId = ingestionRunStore.start(sourceId, NewsQuery.us("identity conflict " + testId), correlationId);
        var providerUrl = URI.create("https://reuters.test/" + testId + "/provider-story");
        var canonicalUrl = URI.create("https://ap.test/" + testId + "/canonical-story");
        var providerArticle = article("stable-" + testId, providerUrl, "Reuters");
        var canonicalArticle = article("other-" + testId, canonicalUrl, "Associated Press");

        assertThat(ingestArticle.execute(
                        sourceId, runId, correlationId, FetchedArticle.withoutPayload(providerArticle)))
                .isEqualTo(ArticleSaveOutcome.STORED);
        assertThat(ingestArticle.execute(
                        sourceId,
                        runId,
                        correlationId,
                        fetchedArticleWithIdentity(canonicalArticle, ArticleUrlIdentityKind.VERIFIED_CANONICAL)))
                .isEqualTo(ArticleSaveOutcome.STORED);

        var conflictingDelivery = article(providerArticle.providerExternalId(), canonicalUrl, "Reuters");
        assertThatThrownBy(() -> ingestArticle.execute(
                        sourceId,
                        runId,
                        correlationId,
                        fetchedArticleWithIdentity(conflictingDelivery, ArticleUrlIdentityKind.VERIFIED_CANONICAL)))
                .isInstanceOf(ArticleIdentityConflictException.class)
                .hasMessageContaining("VERIFIED_CANONICAL")
                .hasMessageContaining("PROVIDER_EXTERNAL_ID");
    }

    @Test
    void postgresTreatsCleanAndTrackingUrlsAsTheSameArticle() {
        String testId = UUID.randomUUID().toString();
        var sourceId = newsSourceRepository.registerAndRequireEnabled(source("url-policy-" + testId));
        var correlationId = UUID.randomUUID();
        var runId = ingestionRunStore.start(sourceId, NewsQuery.us("URL policy " + testId), correlationId);
        var cleanUrl = URI.create("https://publisher.test/" + testId + "/story?id=42");
        var trackedUrl =
                URI.create("https://publisher.test/" + testId + "/story?utm_source=rss&id=42&fbclid=x#section");

        assertThat(ingestArticle.execute(
                        sourceId,
                        runId,
                        correlationId,
                        FetchedArticle.withoutPayload(article("clean-" + testId, cleanUrl, "Reuters"))))
                .isEqualTo(ArticleSaveOutcome.STORED);
        assertThat(ingestArticle.execute(
                        sourceId,
                        runId,
                        correlationId,
                        FetchedArticle.withoutPayload(article("tracked-" + testId, trackedUrl, "Reuters"))))
                .isEqualTo(ArticleSaveOutcome.DUPLICATE);
        ingestionRunStore.complete(runId, 2, 1, 1, 0);
    }

    @Test
    void postgresStoresAnIndependentCheckpointForEachQuery() {
        String testId = UUID.randomUUID().toString();
        var sourceId = newsSourceRepository.registerAndRequireEnabled(source("checkpoint-" + testId));
        var firstQuery = NewsQuery.us("checkpoint query " + testId);
        var secondQuery = NewsQuery.us("another checkpoint query " + testId);
        var checkpoint = Instant.parse("2026-10-08T12:34:56Z");

        assertThat(ingestionCheckpointStore.find(sourceId, firstQuery)).isEmpty();

        ingestionCheckpointStore.save(sourceId, firstQuery, checkpoint);
        ingestionCheckpointStore.save(sourceId, firstQuery, checkpoint.minusSeconds(60));

        assertThat(ingestionCheckpointStore.find(sourceId, firstQuery)).contains(checkpoint);
        assertThat(ingestionCheckpointStore.find(sourceId, secondQuery)).isEmpty();
    }

    @Test
    void postgresStopsRetryingOneArticleAfterConfiguredAttemptLimit() {
        String testId = UUID.randomUUID().toString();
        var sourceId = newsSourceRepository.registerAndRequireEnabled(source("failure-" + testId));
        var query = NewsQuery.us("failure retry " + testId);
        var location = "https://news.google.test/articles/" + testId;
        var failure = NewsFetchFailure.retryable(
                location,
                NewsFetchFailureType.PUBLISHER_UNAVAILABLE,
                "Publisher returned HTTP 503",
                Instant.parse("2026-10-08T12:00:00Z"));

        assertThat(recordFailureAttempt(sourceId, query, failure)).isEqualTo(IngestionFailureDecision.RETRY);
        assertThat(recordFailureAttempt(sourceId, query, failure)).isEqualTo(IngestionFailureDecision.RETRY);
        assertThat(recordFailureAttempt(sourceId, query, failure)).isEqualTo(IngestionFailureDecision.DEAD);

        var row = jdbcClient
                .sql("""
                        SELECT state, attempt_count
                        FROM article_ingestion_failures
                        WHERE source_id = :sourceId
                          AND location = :location
                        """)
                .param("sourceId", sourceId)
                .param("location", location)
                .query((resultSet, rowNumber) ->
                        new Object[] {resultSet.getString("state"), resultSet.getInt("attempt_count")})
                .single();
        assertThat(row[0]).isEqualTo("DEAD");
        assertThat(row[1]).isEqualTo(3);

        ingestionFailureStore.resolve(sourceId, location);
        var resolvedState = jdbcClient
                .sql("""
                        SELECT state
                        FROM article_ingestion_failures
                        WHERE source_id = :sourceId
                          AND location = :location
                        """)
                .param("sourceId", sourceId)
                .param("location", location)
                .query(String.class)
                .single();
        assertThat(resolvedState).isEqualTo("RESOLVED");
    }

    private IngestionFailureDecision recordFailureAttempt(UUID sourceId, NewsQuery query, NewsFetchFailure failure) {
        var runId = ingestionRunStore.start(sourceId, query, UUID.randomUUID());
        var decision = ingestionFailureStore.record(runId, sourceId, failure);
        ingestionRunStore.recordFailure(runId, failure);
        ingestionRunStore.complete(runId, 1, 0, 0, 1);
        return decision;
    }

    private static NewsSourceDefinition source(String code) {
        return source(code, NewsSourceType.GOOGLE_NEWS_RSS);
    }

    private static NewsSourceDefinition source(String code, NewsSourceType adapterType) {
        return new NewsSourceDefinition(code, "Integration Test Source", adapterType);
    }

    private static NewsArticle article(String testId, String slug, String publisher) {
        return article(
                "provider-" + testId + "-" + slug,
                URI.create("https://publisher.test/" + testId + "/" + slug),
                publisher);
    }

    private static NewsArticle article(String providerExternalId, URI canonicalUrl, String publisher) {
        return article(
                providerExternalId,
                canonicalUrl,
                publisher,
                "Energy market update",
                "A sufficiently useful article body.");
    }

    private static NewsArticle article(
            String providerExternalId, URI canonicalUrl, String publisher, String title, String content) {
        return new NewsArticle(
                providerExternalId,
                URI.create("https://aggregator.test/articles/" + providerExternalId),
                canonicalUrl,
                title,
                publisher,
                Instant.parse("2026-10-02T12:00:00Z"),
                content,
                "en");
    }

    private static FetchedArticle fetchedArticleWithIdentity(NewsArticle article, ArticleUrlIdentityKind identityKind) {
        return new FetchedArticle(
                article, List.of(), List.of(new ArticleUrlIdentity(identityKind, article.canonicalUrl())));
    }

    private static FetchedArticle fetchedArticle(String providerExternalId, URI finalUrl, byte[] json) {
        return new FetchedArticle(
                article(providerExternalId, finalUrl, "Reuters"),
                List.of(new SourcePayload(
                        SourcePayloadKind.GNEWS_ARTICLE_JSON,
                        finalUrl,
                        finalUrl,
                        "application/json",
                        json,
                        Instant.parse("2026-10-09T12:00:00Z"))),
                List.of(new ArticleUrlIdentity(ArticleUrlIdentityKind.FINAL_URL, finalUrl)));
    }

    private static byte[] unzip(byte[] compressed) {
        try (var input = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            return input.readAllBytes();
        } catch (IOException exception) {
            throw new AssertionError("Could not decompress stored source payload", exception);
        }
    }

    private record RawPayloadRow(
            String kind,
            String mediaType,
            String compression,
            byte[] payload,
            int uncompressedSize,
            String fingerprint) {}
}
