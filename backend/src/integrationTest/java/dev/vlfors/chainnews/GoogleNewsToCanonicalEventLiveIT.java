package dev.vlfors.chainnews;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.SpringBootVersion;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Day 17 live run: Google News RSS → Article → EventMention → canonical Event.
 *
 * <p>Drives an already running application only through the public ingestion
 * endpoint, then observes PostgreSQL and Kafka and writes the evidence package.
 * It never calls internal use cases and never cleans data or evidence.</p>
 */
@EnabledIfEnvironmentVariable(named = "CHAINNEWS_DAY17_LIVE_IT", matches = "(?i)true")
class GoogleNewsToCanonicalEventLiveIT {

    private static final String REDACTED = "***REDACTED***";
    private static final Duration POLL = Duration.ofSeconds(2);
    private static final Duration FIRST_EVENT_TIMEOUT = Duration.ofMinutes(5);
    private static final Duration REDELIVERY_WAIT = Duration.ofSeconds(20);
    private static final int MAX_QUERY_ATTEMPTS = 3;
    private static final String NEWS_RECEIVED_TOPIC = "news.received";
    private static final String RESOLUTION_TOPIC = "event-mention.resolution-requested.v1";

    private final ObjectMapper json = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();
    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final List<Map<String, Object>> timeline = new ArrayList<>();
    private final List<String> limitations = new ArrayList<>();

    private JdbcClient db;
    private Path reportDir;
    private String apiKey;

    @Test
    void googleNewsReachesCanonicalEvent() throws Exception {
        var settings = preflight();
        var runId = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
                        .withZone(ZoneOffset.UTC)
                        .format(Instant.now()) + "-" + UUID.randomUUID();
        reportDir = Path.of(settings.get("reportRoot")).resolve(runId);
        Files.createDirectories(reportDir);
        var startedAt = Instant.now();
        mark("evidence run started", Map.of("evidenceRunId", runId));

        var usageBefore = openRouterUsage();
        mark("provider usage before", usageBefore);
        var countsBefore = tableCounts();

        Attempt main = null;
        var attempts = new ArrayList<Map<String, Object>>();
        var queries = settings.get("queries").split("\\|");
        for (int i = 0; i < Math.min(queries.length, MAX_QUERY_ATTEMPTS); i++) {
            var attempt = ingest(queries[i].strip(), settings, i + 1);
            attempts.add(attempt.summary());
            if (attempt.articleIds().isEmpty()) {
                mark("attempt has no new article", attempt.summary());
                continue;
            }
            attempt.firstEvent = awaitFirstEvent(attempt, usageBefore, settings);
            if (attempt.firstEvent != null || attempt.budgetExceeded) {
                main = attempt;
                break;
            }
            if (count(
                            "SELECT COUNT(*) FROM event_mentions m JOIN event_extraction_runs r "
                                    + "ON r.id = m.extraction_run_id WHERE r.article_id IN (:ids)",
                            attempt.articleIds())
                    > 0) {
                // Mentions exist but no Event within the timeout: a pipeline failure.
                main = attempt;
                break;
            }
            mark("attempt produced zero mentions", attempt.summary());
        }

        var verdict = "INCONCLUSIVE";
        var reasons = new ArrayList<String>();
        Map<String, Object> redelivery = Map.of("executed", false);
        Map<String, Object> repeatIngestion = Map.of("executed", false);
        var settled = false;
        if (main != null && main.firstEvent != null && !main.budgetExceeded) {
            settled = awaitSettled(main, usageBefore, settings);
            redelivery = redeliverNewsReceived(main);
            repeatIngestion = repeatIngestion(main, settings);
        }

        var usageAfter = openRouterUsage();
        mark("provider usage after", usageAfter);
        var countsAfter = tableCounts();

        var trace = main == null
                ? new Trace(List.of(), List.of(), List.of(), List.of(), List.of(), List.of())
                : trace(main);
        writeDatabaseEvidence(main, trace);
        writeKafkaEvidence(trace, startedAt);
        writeProviderPlaceholders();
        copyApplicationLog(settings);

        verdict = verdict(main, trace, settled, redelivery, repeatIngestion, reasons);
        mark("verdict", Map.of("result", verdict, "reasons", reasons));
        write("timeline.json", timeline);
        writeManifest(runId, startedAt, settings, attempts, main, trace, usageBefore, usageAfter, verdict, reasons);
        writeReadme(
                runId,
                settings,
                attempts,
                main,
                trace,
                countsBefore,
                countsAfter,
                redelivery,
                repeatIngestion,
                usageBefore,
                usageAfter,
                verdict,
                reasons);
        redactAll();
        verifyManifestIds(trace);
        writeHashes();

        System.out.println("Day 17 evidence: " + reportDir.toAbsolutePath() + " result=" + verdict);
        assertThat(verdict).as(String.join("; ", reasons)).isNotEqualTo("FAIL");
    }

    // ---------------------------------------------------------------- preflight

    private Map<String, String> preflight() throws Exception {
        var settings = new LinkedHashMap<String, String>();
        settings.put("baseUrl", env("CHAINNEWS_DAY17_BASE_URL", "http://127.0.0.1:8080"));
        settings.put("queries", env("CHAINNEWS_DAY17_QUERIES", "bitcoin OR ethereum"));
        settings.put("language", env("CHAINNEWS_DAY17_LANGUAGE", "en"));
        settings.put("country", env("CHAINNEWS_DAY17_COUNTRY", "US"));
        settings.put("reportRoot", env("CHAINNEWS_DAY17_REPORT_ROOT", "../articles/day 17/report"));
        settings.put("settleTimeout", env("CHAINNEWS_DAY17_SETTLE_TIMEOUT", "PT60M"));
        settings.put("budgetUsd", env("CHAINNEWS_DAY17_BUDGET_USD", "10"));
        settings.put("maxArticles", env("CHAINNEWS_GOOGLE_NEWS_MAX_ARTICLES_PER_RUN", "100"));
        settings.put("appLog", env("CHAINNEWS_DAY17_APP_LOG", ""));
        settings.put("kafka", env("CHAINNEWS_KAFKA_BOOTSTRAP_SERVERS", "localhost:9092"));
        settings.put("profile", env("SPRING_PROFILES_ACTIVE", "openrouter"));
        for (var name : List.of(
                "CHAINNEWS_EVENT_EXTRACTION_MODEL",
                "CHAINNEWS_EVENT_EMBEDDING_MODEL",
                "CHAINNEWS_EVENT_EMBEDDING_MODEL_VERSION",
                "CHAINNEWS_EVENT_EMBEDDING_DIMENSIONS",
                "CHAINNEWS_POSTGRES_URL",
                "CHAINNEWS_POSTGRES_USER",
                "CHAINNEWS_POSTGRES_PASSWORD",
                "CHAINNEWS_OPENROUTER_API_KEY")) {
            assertThat(System.getenv(name)).as(name + " must be set").isNotBlank();
        }
        settings.put("extractionModel", System.getenv("CHAINNEWS_EVENT_EXTRACTION_MODEL"));
        settings.put("embeddingModel", System.getenv("CHAINNEWS_EVENT_EMBEDDING_MODEL"));
        settings.put("embeddingModelVersion", System.getenv("CHAINNEWS_EVENT_EMBEDDING_MODEL_VERSION"));
        settings.put("embeddingDimensions", System.getenv("CHAINNEWS_EVENT_EMBEDDING_DIMENSIONS"));
        apiKey = System.getenv("CHAINNEWS_OPENROUTER_API_KEY");
        db = JdbcClient.create(new DriverManagerDataSource(
                System.getenv("CHAINNEWS_POSTGRES_URL"),
                System.getenv("CHAINNEWS_POSTGRES_USER"),
                System.getenv("CHAINNEWS_POSTGRES_PASSWORD")));
        var health = http.send(
                HttpRequest.newBuilder(URI.create(settings.get("baseUrl") + "/actuator/health"))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(health.body()).as("application health").contains("\"UP\"");
        return settings;
    }

    // ---------------------------------------------------------------- ingestion

    private Attempt ingest(String query, Map<String, String> settings, int number) throws Exception {
        var startedAt = OffsetDateTime.now(ZoneOffset.UTC);
        var url = settings.get("baseUrl") + "/api/v1/ingestion/google-news?query="
                + URLEncoder.encode(query, StandardCharsets.UTF_8)
                + "&language=" + settings.get("language")
                + "&country=" + settings.get("country");
        var request = new LinkedHashMap<String, Object>();
        request.put("method", "POST");
        request.put("url", url);
        request.put("query", query);
        request.put("language", settings.get("language"));
        request.put("country", settings.get("country"));
        request.put("maxArticlesPerRun", Integer.parseInt(settings.get("maxArticles")));
        request.put("sentAt", startedAt.toString());
        var response = http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofMinutes(10))
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        var suffix = number == 1 ? "" : "-attempt-" + number;
        write("http/01-ingestion-request" + suffix + ".json", request);
        write(
                "http/02-ingestion-response" + suffix + ".json",
                Map.of(
                        "status", response.statusCode(),
                        "receivedAt", OffsetDateTime.now(ZoneOffset.UTC).toString(),
                        "body", parseOrText(response.body())));
        mark("ingestion request completed", Map.of("query", query, "httpStatus", response.statusCode()));
        saveRssCopy(query, settings, suffix);

        var run = db.sql("""
                        SELECT id, correlation_id, status, stored_count
                        FROM ingestion_runs
                        WHERE started_at >= :startedAt - INTERVAL '5 seconds'
                          AND query = :query
                        ORDER BY started_at DESC
                        LIMIT 1
                        """)
                .param("startedAt", startedAt)
                .param("query", query)
                .query((row, n) ->
                        new UUID[] {row.getObject("id", UUID.class), row.getObject("correlation_id", UUID.class)})
                .optional()
                .orElseThrow(() -> new AssertionError("no ingestion_runs row for " + query));
        await(
                "ingestion run finished",
                Duration.ofMinutes(10),
                () -> db.sql("SELECT status IN ('COMPLETED','PARTIALLY_COMPLETED','FAILED') "
                                + "FROM ingestion_runs WHERE id = :id")
                        .param("id", run[0])
                        .query(Boolean.class)
                        .single());
        var articleIds = db.sql("""
                        SELECT article_id
                        FROM article_deliveries
                        WHERE ingestion_run_id = :runId AND outcome = 'STORED'
                        ORDER BY received_at, id
                        """).param("runId", run[0]).query(UUID.class).list();
        var attempt = new Attempt(number, query, run[0], run[1], response.statusCode(), articleIds);
        mark("ingestion run finished", attempt.summary());
        return attempt;
    }

    private UUID awaitFirstEvent(Attempt attempt, Map<String, Object> usageBefore, Map<String, String> settings)
            throws Exception {
        var deadline = Instant.now().plus(FIRST_EVENT_TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            var event = db.sql("""
                            SELECT a.event_id
                            FROM event_mention_assignments a
                            JOIN event_resolution_decisions d ON d.assignment_id = a.id
                            JOIN event_mentions m ON m.id = a.mention_id
                            JOIN event_extraction_runs r ON r.id = m.extraction_run_id
                            WHERE r.article_id IN (:ids)
                              AND a.active
                              AND d.outcome IN ('CREATE_NEW', 'ATTACH_EXISTING')
                            ORDER BY d.created_at, d.id
                            LIMIT 1
                            """)
                    .param("ids", attempt.articleIds())
                    .query(UUID.class)
                    .optional();
            if (event.isPresent()) {
                mark("first canonical Event", Map.of("eventId", event.get()));
                return event.get();
            }
            if (budgetExceeded(usageBefore, settings)) {
                attempt.budgetExceeded = true;
                return null;
            }
            Thread.sleep(POLL);
        }
        mark("first canonical Event timeout", Map.of("timeout", FIRST_EVENT_TIMEOUT.toString()));
        return null;
    }

    private boolean awaitSettled(Attempt attempt, Map<String, Object> usageBefore, Map<String, String> settings)
            throws Exception {
        var deadline = Instant.now().plus(Duration.parse(settings.get("settleTimeout")));
        var lastProgress = "";
        while (Instant.now().isBefore(deadline)) {
            var pending = db.sql("""
                            SELECT
                              (SELECT COUNT(*) FROM articles
                               WHERE id IN (:ids)
                                 AND processing_state NOT IN ('COMPLETED', 'FAILED'))
                            + (SELECT COUNT(*) FROM outbox_events
                               WHERE status IN ('PENDING', 'IN_PROGRESS'))
                            + (SELECT COUNT(*) FROM event_mentions m
                               JOIN event_extraction_runs r ON r.id = m.extraction_run_id
                               WHERE r.article_id IN (:ids)
                                 AND NOT EXISTS (
                                     SELECT 1 FROM event_mention_progression_decisions p
                                     WHERE p.mention_id = m.id
                                       AND (p.disposition = 'RETAIN_ONLY'
                                            OR EXISTS (SELECT 1 FROM event_resolution_decisions d
                                                       WHERE d.mention_id = m.id))))
                            """)
                    .param("ids", attempt.articleIds())
                    .query(Long.class)
                    .single();
            var progress = "pending=" + pending;
            if (!progress.equals(lastProgress)) {
                mark("settling", Map.of("pendingWork", pending));
                lastProgress = progress;
            }
            if (pending == 0) {
                mark("pipeline settled", Map.of());
                return true;
            }
            if (budgetExceeded(usageBefore, settings)) {
                attempt.budgetExceeded = true;
                limitations.add("Budget limit reached while settling; remaining work was not awaited.");
                return false;
            }
            Thread.sleep(POLL);
        }
        limitations.add("Pipeline did not settle within " + settings.get("settleTimeout"));
        mark("settle timeout", Map.of());
        return false;
    }

    // ---------------------------------------------------------------- IT-02 / IT-03

    private Map<String, Object> redeliverNewsReceived(Attempt attempt) throws Exception {
        var articleId = selectedArticle(attempt);
        var outbox = db.sql("""
                        SELECT event_id, partition_key, payload::text AS payload
                        FROM outbox_events
                        WHERE event_type = 'news.received' AND aggregate_id = :articleId
                        """)
                .param("articleId", articleId)
                .query((row, n) -> new String[] {
                    row.getString("event_id"), row.getString("partition_key"), row.getString("payload")
                })
                .single();
        var before = traceCounts(attempt);
        try (var producer = new KafkaProducer<String, String>(producerProperties())) {
            producer.send(new ProducerRecord<>(NEWS_RECEIVED_TOPIC, outbox[1], outbox[2]))
                    .get();
        }
        mark("IT-02 news.received redelivered", Map.of("eventId", outbox[0]));
        Thread.sleep(REDELIVERY_WAIT);
        var after = traceCounts(attempt);
        var inbox = count(
                "SELECT COUNT(*) FROM consumer_inbox WHERE event_id IN (:ids)", List.of(UUID.fromString(outbox[0])));
        var result = new LinkedHashMap<String, Object>();
        result.put("executed", true);
        result.put("eventId", outbox[0]);
        result.put("articleId", articleId);
        result.put("countsBefore", before);
        result.put("countsAfter", after);
        result.put("consumerInboxRows", inbox);
        result.put("passed", before.equals(after) && inbox == 1);
        mark("IT-02 checked", result);
        return result;
    }

    private Map<String, Object> repeatIngestion(Attempt main, Map<String, String> settings) throws Exception {
        var before = traceCounts(main);
        var newsReceivedBefore = count(
                "SELECT COUNT(*) FROM outbox_events " + "WHERE event_type = 'news.received' AND aggregate_id IN (:ids)",
                main.articleIds());
        var repeat = ingest(main.query(), settings, 99);
        Thread.sleep(REDELIVERY_WAIT);
        var outcomes = db
                .sql("""
                        SELECT outcome, COUNT(*) AS n
                        FROM article_deliveries
                        WHERE ingestion_run_id = :runId
                        GROUP BY outcome
                        ORDER BY outcome
                        """)
                .param("runId", repeat.runId())
                .query((row, n) -> Map.entry(row.getString("outcome"), row.getLong("n")))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (a, b) -> a, LinkedHashMap::new));
        var knownNotDuplicate = db.sql("""
                        SELECT COUNT(*)
                        FROM article_deliveries
                        WHERE ingestion_run_id = :runId
                          AND article_id IN (:ids)
                          AND outcome <> 'DUPLICATE'
                        """)
                .param("runId", repeat.runId())
                .param("ids", main.articleIds())
                .query(Long.class)
                .single();
        var newsReceivedAfter = count(
                "SELECT COUNT(*) FROM outbox_events " + "WHERE event_type = 'news.received' AND aggregate_id IN (:ids)",
                main.articleIds());
        var after = traceCounts(main);
        var result = new LinkedHashMap<String, Object>();
        result.put("executed", true);
        result.put("ingestionRunId", repeat.runId());
        result.put("correlationId", repeat.correlationId());
        result.put("deliveryOutcomes", outcomes);
        result.put("knownArticlesNotDuplicate", knownNotDuplicate);
        result.put("newsReceivedBefore", newsReceivedBefore);
        result.put("newsReceivedAfter", newsReceivedAfter);
        result.put("countsBefore", before);
        result.put("countsAfter", after);
        result.put("newArticlesStored", repeat.articleIds().size());
        result.put(
                "passed",
                knownNotDuplicate == 0
                        && newsReceivedBefore == newsReceivedAfter
                        && before.get("events").equals(after.get("events"))
                        && before.get("assignments").equals(after.get("assignments")));
        if (!repeat.articleIds().isEmpty()) {
            limitations.add("IT-03 RSS window returned " + repeat.articleIds().size()
                    + " new article(s); they are outside the main trace.");
        }
        mark("IT-03 checked", result);
        return result;
    }

    private Map<String, Long> traceCounts(Attempt attempt) {
        var ids = attempt.articleIds();
        var counts = new LinkedHashMap<String, Long>();
        counts.put(
                "extractionRuns", count("SELECT COUNT(*) FROM event_extraction_runs WHERE article_id IN (:ids)", ids));
        counts.put(
                "mentions",
                count(
                        "SELECT COUNT(*) FROM event_mentions m "
                                + "JOIN event_extraction_runs r ON r.id = m.extraction_run_id "
                                + "WHERE r.article_id IN (:ids)",
                        ids));
        counts.put(
                "resolutionJobs",
                count(
                        "SELECT COUNT(*) FROM outbox_events o "
                                + "JOIN event_mentions m ON m.id = o.aggregate_id "
                                + "JOIN event_extraction_runs r ON r.id = m.extraction_run_id "
                                + "WHERE r.article_id IN (:ids)",
                        ids));
        counts.put(
                "assignments",
                count(
                        "SELECT COUNT(*) FROM event_mention_assignments a "
                                + "JOIN event_mentions m ON m.id = a.mention_id "
                                + "JOIN event_extraction_runs r ON r.id = m.extraction_run_id "
                                + "WHERE r.article_id IN (:ids)",
                        ids));
        // Trace-scoped: a repeated RSS window may legitimately add new articles and Events.
        counts.put(
                "events",
                count(
                        "SELECT COUNT(DISTINCT a.event_id) FROM event_mention_assignments a "
                                + "JOIN event_mentions m ON m.id = a.mention_id "
                                + "JOIN event_extraction_runs r ON r.id = m.extraction_run_id "
                                + "WHERE r.article_id IN (:ids)",
                        ids));
        return counts;
    }

    // ---------------------------------------------------------------- trace and evidence

    private UUID selectedArticle(Attempt attempt) {
        return db.sql("""
                        SELECT r.article_id
                        FROM event_mention_assignments a
                        JOIN event_mentions m ON m.id = a.mention_id
                        JOIN event_extraction_runs r ON r.id = m.extraction_run_id
                        WHERE a.event_id = :eventId
                        ORDER BY a.created_at, a.id
                        LIMIT 1
                        """)
                .param("eventId", attempt.firstEvent)
                .query(UUID.class)
                .single();
    }

    private Trace trace(Attempt attempt) {
        var ids = attempt.articleIds();
        var runs = uuids(
                "SELECT id FROM event_extraction_runs WHERE article_id IN (:ids) " + "ORDER BY created_at, id", ids);
        var mentions = runs.isEmpty()
                ? List.<UUID>of()
                : uuids(
                        "SELECT id FROM event_mentions WHERE extraction_run_id IN (:ids) "
                                + "ORDER BY extraction_run_id, mention_index",
                        runs);
        var decisions = mentions.isEmpty()
                ? List.<UUID>of()
                : uuids(
                        "SELECT id FROM event_resolution_decisions WHERE mention_id IN (:ids) "
                                + "ORDER BY created_at, id",
                        mentions);
        var events = mentions.isEmpty()
                ? List.<UUID>of()
                : uuids(
                        "SELECT DISTINCT event_id FROM event_mention_assignments "
                                + "WHERE mention_id IN (:ids) ORDER BY event_id",
                        mentions);
        var ingestionRuns = new ArrayList<UUID>();
        ingestionRuns.add(attempt.runId());
        return new Trace(ingestionRuns, ids, runs, mentions, decisions, events);
    }

    private void writeDatabaseEvidence(Attempt main, Trace t) throws IOException {
        var runIds = db.sql("SELECT id FROM ingestion_runs WHERE started_at >= "
                        + "(SELECT MIN(started_at) FROM ingestion_runs WHERE id IN (:ids)) "
                        + "ORDER BY started_at")
                .param("ids", nonEmpty(t.ingestionRuns()))
                .query(UUID.class)
                .list();
        var a = nonEmpty(t.articles());
        var m = nonEmpty(t.mentions());
        var e = nonEmpty(t.events());
        dump(
                "news_sources",
                "SELECT * FROM news_sources s WHERE id IN "
                        + "(SELECT source_id FROM ingestion_runs WHERE id IN (:runs))",
                "id",
                Map.of("runs", nonEmpty(runIds)));
        dump(
                "ingestion_runs",
                "SELECT * FROM ingestion_runs WHERE id IN (:runs)",
                "started_at, id",
                Map.of("runs", nonEmpty(runIds)));
        dump("articles", "SELECT * FROM articles WHERE id IN (:a)", "id", Map.of("a", a));
        dump(
                "article_deliveries",
                "SELECT * FROM article_deliveries WHERE ingestion_run_id IN (:runs)",
                "received_at, id",
                Map.of("runs", nonEmpty(runIds)));
        dump("article_source_payloads", """
                SELECT p.id, p.article_delivery_id, p.payload_kind, p.original_url, p.final_url,
                       p.media_type, p.compression, p.uncompressed_size, p.payload_fingerprint,
                       p.fetched_at, p.stored_at,
                       jsonb_build_object('omitted', true, 'bytes', octet_length(p.payload),
                                          'sha256', encode(sha256(p.payload), 'hex')) AS payload
                FROM article_source_payloads p
                JOIN article_deliveries d ON d.id = p.article_delivery_id
                WHERE d.ingestion_run_id IN (:runs)
                """, "id", Map.of("runs", nonEmpty(runIds)));
        dump("outbox_events", """
                SELECT * FROM outbox_events
                WHERE (event_type = 'news.received' AND aggregate_id IN (:a))
                   OR aggregate_id IN (:m)
                """, "created_at, event_id", Map.of("a", a, "m", m));
        dump("consumer_inbox", """
                SELECT * FROM consumer_inbox
                WHERE event_id IN (SELECT event_id FROM outbox_events
                                   WHERE (event_type = 'news.received' AND aggregate_id IN (:a))
                                      OR aggregate_id IN (:m))
                """, "processed_at, event_id", Map.of("a", a, "m", m));
        dump(
                "event_extraction_runs",
                "SELECT * FROM event_extraction_runs WHERE article_id IN (:a)",
                "created_at, id",
                Map.of("a", a));
        dump(
                "event_mentions",
                "SELECT * FROM event_mentions WHERE id IN (:m)",
                "extraction_run_id, mention_index",
                Map.of("m", m));
        dump(
                "event_mention_progression_decisions",
                "SELECT * FROM event_mention_progression_decisions WHERE mention_id IN (:m)",
                "created_at, id",
                Map.of("m", m));
        dump(
                "event_mention_normalizations",
                "SELECT * FROM event_mention_normalizations WHERE mention_id IN (:m)",
                "created_at, id",
                Map.of("m", m));
        dump(
                "mention_entity_resolution_runs",
                "SELECT * FROM mention_entity_resolution_runs WHERE mention_id IN (:m)",
                "created_at, id",
                Map.of("m", m));
        dump("mention_entity_resolutions", """
                SELECT r.* FROM mention_entity_resolutions r
                JOIN mention_entity_resolution_runs run ON run.id = r.run_id
                WHERE run.mention_id IN (:m)
                """, "created_at, id", Map.of("m", m));
        dump("mention_entity_resolution_candidates", """
                SELECT c.* FROM mention_entity_resolution_candidates c
                JOIN mention_entity_resolutions r ON r.id = c.resolution_id
                JOIN mention_entity_resolution_runs run ON run.id = r.run_id
                WHERE run.mention_id IN (:m)
                """, "resolution_id, rank", Map.of("m", m));
        var entityFilter = """
                SELECT selected_entity_id FROM mention_entity_resolutions r
                JOIN mention_entity_resolution_runs run ON run.id = r.run_id
                WHERE run.mention_id IN (:m) AND selected_entity_id IS NOT NULL
                UNION
                SELECT c.entity_id FROM mention_entity_resolution_candidates c
                JOIN mention_entity_resolutions r ON r.id = c.resolution_id
                JOIN mention_entity_resolution_runs run ON run.id = r.run_id
                WHERE run.mention_id IN (:m)
                """;
        dump("entities", "SELECT * FROM entities WHERE id IN (" + entityFilter + ")", "id", Map.of("m", m));
        dump(
                "entity_aliases",
                "SELECT * FROM entity_aliases WHERE entity_id IN (" + entityFilter + ")",
                "id",
                Map.of("m", m));
        dump("event_mention_embeddings", """
                SELECT id, mention_id, representation_version, representation_hash, representation,
                       provider, model, model_version, dimensions, created_at,
                       jsonb_build_object('omitted', true,
                                          'dimensions', cardinality(embedding),
                                          'sha256', encode(sha256(convert_to(embedding::text, 'UTF8')), 'hex'))
                           AS embedding
                FROM event_mention_embeddings WHERE mention_id IN (:m)
                """, "created_at, id", Map.of("m", m));
        dump(
                "event_resolution_decisions",
                "SELECT * FROM event_resolution_decisions WHERE mention_id IN (:m)",
                "created_at, id",
                Map.of("m", m));
        dump(
                "event_mention_assignments",
                "SELECT * FROM event_mention_assignments WHERE mention_id IN (:m)",
                "created_at, id",
                Map.of("m", m));
        dump("events", "SELECT * FROM events WHERE id IN (:e)", "id", Map.of("e", e));
        dump(
                "event_constraint_snapshots",
                "SELECT * FROM event_constraint_snapshots WHERE event_id IN (:e)",
                "event_id, snapshot_version",
                Map.of("e", e));
        writeTraceJson(main, t);
    }

    private void writeTraceJson(Attempt main, Trace t) throws IOException {
        var root = json.createObjectNode();
        if (main == null) {
            write("db/trace.json", root);
            return;
        }
        root.put("ingestionRunId", main.runId().toString());
        root.put("correlationId", main.correlationId().toString());
        var articles = root.putArray("articles");
        for (var articleId : t.articles()) {
            var article = (ObjectNode) jsonRow("""
                    SELECT id, title, canonical_url, publisher, processing_state FROM articles
                    WHERE id = :id
                    """, articleId);
            var runs = article.putArray("extractionRuns");
            for (var runId : uuids(
                    "SELECT id FROM event_extraction_runs WHERE article_id IN (:ids) " + "ORDER BY created_at, id",
                    List.of(articleId))) {
                var run = (ObjectNode) jsonRow(
                        "SELECT id, mention_count, extractor_version, "
                                + "prompt_version, schema_version, model FROM event_extraction_runs "
                                + "WHERE id = :id",
                        runId);
                var mentions = run.putArray("mentions");
                for (var mentionId : uuids(
                        "SELECT id FROM event_mentions WHERE extraction_run_id " + "IN (:ids) ORDER BY mention_index",
                        List.of(runId))) {
                    var mention = (ObjectNode) jsonRow("""
                            SELECT m.id, m.mention_index, m.event_type, m.modality, m.statement,
                                   (SELECT jsonb_agg(jsonb_build_object('policyVersion', p.policy_version,
                                           'disposition', p.disposition, 'reason', p.reason)
                                           ORDER BY p.created_at)
                                    FROM event_mention_progression_decisions p
                                    WHERE p.mention_id = m.id) AS progression,
                                   (SELECT jsonb_agg(jsonb_build_object('id', d.id, 'outcome', d.outcome,
                                           'reason', d.reason, 'resolvedEventId', d.resolved_event_id,
                                           'assignmentId', d.assignment_id)
                                           ORDER BY d.created_at)
                                    FROM event_resolution_decisions d
                                    WHERE d.mention_id = m.id) AS decisions,
                                   (SELECT jsonb_agg(jsonb_build_object('assignmentId', a.id,
                                           'eventId', a.event_id, 'active', a.active)
                                           ORDER BY a.created_at)
                                    FROM event_mention_assignments a
                                    WHERE a.mention_id = m.id) AS assignments
                            FROM event_mentions m WHERE m.id = :id
                            """, mentionId);
                    mentions.add(mention);
                }
                runs.add(run);
            }
            articles.add(article);
        }
        write("db/trace.json", root);
    }

    private void writeKafkaEvidence(Trace t, Instant startedAt) throws IOException {
        var newsEventIds = t.articles().isEmpty()
                ? List.<String>of()
                : db.sql("SELECT event_id::text FROM outbox_events WHERE event_type = 'news.received' "
                                + "AND aggregate_id IN (:ids)")
                        .param("ids", t.articles())
                        .query(String.class)
                        .list();
        var resolutionEventIds = t.mentions().isEmpty()
                ? List.<String>of()
                : db.sql("SELECT event_id::text FROM outbox_events WHERE aggregate_id IN (:ids)")
                        .param("ids", t.mentions())
                        .query(String.class)
                        .list();
        var properties = new Properties();
        properties.put(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, env("CHAINNEWS_KAFKA_BOOTSTRAP_SERVERS", "localhost:9092"));
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        var news = json.createArrayNode();
        var resolution = json.createArrayNode();
        var dead = json.createArrayNode();
        try (var consumer = new KafkaConsumer<String, String>(properties)) {
            var topics = consumer.listTopics(Duration.ofSeconds(10));
            var partitions = new ArrayList<TopicPartition>();
            for (var entry : topics.entrySet()) {
                var topic = entry.getKey();
                if (topic.equals(NEWS_RECEIVED_TOPIC) || topic.equals(RESOLUTION_TOPIC) || topic.endsWith(".DLT")) {
                    entry.getValue().forEach(p -> partitions.add(new TopicPartition(topic, p.partition())));
                }
            }
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            var end = consumer.endOffsets(partitions);
            while (partitions.stream().anyMatch(p -> consumer.position(p) < end.get(p))) {
                for (var record : consumer.poll(Duration.ofSeconds(2))) {
                    var node = json.createObjectNode();
                    node.put("topic", record.topic());
                    node.put("partition", record.partition());
                    node.put("offset", record.offset());
                    node.put(
                            "timestamp",
                            Instant.ofEpochMilli(record.timestamp()).toString());
                    node.put("key", record.key());
                    var headers = node.putObject("headers");
                    record.headers().forEach(h -> headers.put(h.key(), new String(h.value(), StandardCharsets.UTF_8)));
                    node.set("value", parseOrText(record.value()));
                    var value = record.value() == null ? "" : record.value();
                    if (record.topic().endsWith(".DLT")) {
                        if (record.timestamp() >= startedAt.toEpochMilli()) {
                            dead.add(node);
                        }
                    } else if (record.topic().equals(NEWS_RECEIVED_TOPIC)
                            && newsEventIds.stream().anyMatch(value::contains)) {
                        news.add(node);
                    } else if (record.topic().equals(RESOLUTION_TOPIC)
                            && resolutionEventIds.stream().anyMatch(value::contains)) {
                        resolution.add(node);
                    }
                }
            }
        }
        write("kafka/news-received.json", news);
        write("kafka/resolution-requested.json", resolution);
        write("kafka/dead-letter-records.json", dead);
        mark(
                "kafka evidence captured",
                Map.of(
                        "newsReceived",
                        news.size(),
                        "resolutionRequested",
                        resolution.size(),
                        "deadLetters",
                        dead.size()));
    }

    private void writeProviderPlaceholders() throws IOException {
        var reason = "The running application does not expose raw OpenRouter HTTP bodies; "
                + "intercepting them would require a proxy that also sees the Authorization header. "
                + "The validated extraction result is stored in db/event_extraction_runs.json "
                + "and embedding metadata in db/event_mention_embeddings.json.";
        for (var name : List.of(
                "extraction-provider-request",
                "extraction-provider-response",
                "embedding-provider-request",
                "embedding-provider-response")) {
            write("http/" + name + ".json", Map.of("captured", false, "reason", reason));
        }
        limitations.add("Raw provider bodies were not captured (see http/*-provider-*.json).");
    }

    /**
     * The application does not persist the RSS body, so the runner fetches the
     * same feed URL immediately after ingestion. It is a second request, not
     * the exact bytes the application parsed.
     */
    private void saveRssCopy(String query, Map<String, String> settings, String suffix) {
        var language = settings.get("language");
        var country = settings.get("country");
        var url = "https://news.google.com/rss/search?q="
                + URLEncoder.encode(query, StandardCharsets.UTF_8).replace("+", "%20")
                + "&hl=" + language + "-" + country + "&gl=" + country
                + "&ceid=" + country + ":" + language;
        try {
            var response = http.send(
                    HttpRequest.newBuilder(URI.create(url))
                            .timeout(Duration.ofSeconds(30))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            Files.createDirectories(reportDir.resolve("http"));
            Files.writeString(reportDir.resolve("http/google-rss-response" + suffix + ".xml"), response.body());
            if (suffix.isEmpty()) {
                limitations.add("http/google-rss-response.xml is a copy fetched by the runner "
                        + "right after ingestion, not the exact bytes parsed by the application.");
            }
        } catch (Exception exception) {
            limitations.add(
                    "RSS copy could not be fetched: " + exception.getClass().getSimpleName());
        }
    }

    private void copyApplicationLog(Map<String, String> settings) throws IOException {
        var source = settings.get("appLog");
        if (source.isBlank() || !Files.exists(Path.of(source))) {
            write(
                    "logs/application.log.json",
                    Map.of("captured", false, "reason", "CHAINNEWS_DAY17_APP_LOG was not provided"));
            return;
        }
        Files.createDirectories(reportDir.resolve("logs"));
        Files.copy(Path.of(source), reportDir.resolve("logs/application.log"));
    }

    // ---------------------------------------------------------------- verdict and report

    private String verdict(
            Attempt main,
            Trace t,
            boolean settled,
            Map<String, Object> redelivery,
            Map<String, Object> repeat,
            List<String> reasons) {
        if (main == null) {
            reasons.add("No query attempt produced a new article with mentions.");
            return "INCONCLUSIVE";
        }
        if (main.budgetExceeded) {
            reasons.add("Provider budget reached before the run completed.");
            return "INCONCLUSIVE";
        }
        if (main.firstEvent == null) {
            reasons.add("Mentions were stored but no canonical Event appeared within " + FIRST_EVENT_TIMEOUT + ".");
            return "FAIL";
        }
        var ids = t.mentions();
        check(reasons, settled, "pipeline settled with no pending article/outbox/mention work");
        check(
                reasons,
                count(
                                "SELECT COUNT(*) FROM ingestion_runs WHERE id IN (:ids) "
                                        + "AND status IN ('COMPLETED','PARTIALLY_COMPLETED') AND stored_count > 0",
                                List.of(main.runId()))
                        == 1,
                "ingestion run completed with stored articles");
        check(
                reasons,
                count(
                                "SELECT COUNT(*) FROM event_extraction_runs WHERE article_id IN (:ids) "
                                        + "AND mention_count > 0",
                                t.articles())
                        > 0,
                "extraction run with mentions");
        var event = main.firstEvent;
        var mention = db.sql("SELECT mention_id FROM event_mention_assignments "
                        + "WHERE event_id = :e AND active ORDER BY created_at LIMIT 1")
                .param("e", event)
                .query(UUID.class)
                .single();
        check(
                reasons,
                count("SELECT COUNT(*) FROM event_mention_normalizations WHERE mention_id IN (:ids)", List.of(mention))
                        > 0,
                "normalization for resolved mention");
        check(
                reasons,
                count(
                                "SELECT COUNT(*) FROM mention_entity_resolution_runs WHERE mention_id IN (:ids)",
                                List.of(mention))
                        > 0,
                "entity resolution for resolved mention");
        check(
                reasons,
                count("SELECT COUNT(*) FROM event_mention_embeddings WHERE mention_id IN (:ids)", List.of(mention)) > 0,
                "embedding for resolved mention");
        check(
                reasons,
                count("SELECT COUNT(*) FROM event_constraint_snapshots WHERE event_id IN (:ids)", List.of(event)) > 0,
                "constraint snapshot for Event");
        check(reasons, count("""
                SELECT COUNT(*) FROM consumer_inbox i
                JOIN outbox_events o ON o.event_id = i.event_id
                WHERE o.status = 'PUBLISHED' AND o.aggregate_id IN (:ids)
                """, List.of(mention)) > 0, "resolution job published and consumed");
        check(reasons, count("""
                SELECT COUNT(*) FROM consumer_inbox i
                JOIN outbox_events o ON o.event_id = i.event_id
                WHERE o.status = 'PUBLISHED' AND o.event_type = 'news.received'
                  AND o.aggregate_id IN (:ids)
                """, t.articles()) > 0, "news.received published and consumed");
        check(
                reasons,
                count(
                                "SELECT COUNT(*) FROM outbox_events WHERE status IN ('DEAD','IN_PROGRESS') "
                                        + "AND (aggregate_id IN (:ids))",
                                Stream.concat(t.articles().stream(), ids.stream())
                                        .toList())
                        == 0,
                "no DEAD or stuck IN_PROGRESS outbox events");
        check(reasons, readArray("kafka/dead-letter-records.json").isEmpty(), "no DLT records");
        check(reasons, Boolean.TRUE.equals(redelivery.get("passed")), "IT-02 redelivery created no duplicates");
        check(reasons, Boolean.TRUE.equals(repeat.get("passed")), "IT-03 repeated ingestion created no duplicates");
        return reasons.stream().anyMatch(r -> r.startsWith("FAILED")) ? "FAIL" : "PASS";
    }

    private static void check(List<String> reasons, boolean ok, String name) {
        reasons.add((ok ? "OK: " : "FAILED: ") + name);
    }

    private void writeManifest(
            String runId,
            Instant startedAt,
            Map<String, String> settings,
            List<Map<String, Object>> attempts,
            Attempt main,
            Trace t,
            Map<String, Object> usageBefore,
            Map<String, Object> usageAfter,
            String verdict,
            List<String> reasons)
            throws Exception {
        var manifest = new LinkedHashMap<String, Object>();
        manifest.put("evidenceRunId", runId);
        manifest.put("startedAt", startedAt.toString());
        manifest.put("finishedAt", Instant.now().toString());
        manifest.put(
                "git",
                Map.of(
                        "commit",
                        git("rev-parse", "HEAD"),
                        "dirty",
                        !git("status", "--porcelain").isBlank()));
        manifest.put(
                "application",
                Map.of(
                        "profile", settings.get("profile"),
                        "baseUrl", settings.get("baseUrl"),
                        "java", System.getProperty("java.version"),
                        "springBoot", String.valueOf(SpringBootVersion.getVersion())));
        manifest.put("query", main == null ? null : main.query());
        manifest.put("language", settings.get("language"));
        manifest.put("country", settings.get("country"));
        manifest.put("maxArticlesPerRun", Integer.parseInt(settings.get("maxArticles")));
        manifest.put("attempts", attempts);
        manifest.put(
                "extraction",
                Map.of(
                        "provider",
                        "openrouter",
                        "model",
                        settings.get("extractionModel"),
                        "versions",
                        distinct(
                                "SELECT DISTINCT jsonb_build_object('extractor', extractor_version, "
                                        + "'prompt', prompt_version, 'schema', schema_version, 'segmenter', segmenter_version, "
                                        + "'model', model)::text FROM event_extraction_runs WHERE article_id IN (:ids)",
                                t.articles())));
        manifest.put(
                "embedding",
                Map.of(
                        "provider",
                        "openrouter",
                        "model",
                        settings.get("embeddingModel"),
                        "modelVersion",
                        settings.get("embeddingModelVersion"),
                        "dimensions",
                        Integer.parseInt(settings.get("embeddingDimensions")),
                        "representationVersions",
                        distinct(
                                "SELECT DISTINCT representation_version "
                                        + "FROM event_mention_embeddings WHERE mention_id IN (:ids)",
                                t.mentions())));
        manifest.put(
                "versions",
                Map.of(
                        "normalization",
                                distinct(
                                        "SELECT DISTINCT normalization_version "
                                                + "FROM event_mention_normalizations WHERE mention_id IN (:ids)",
                                        t.mentions()),
                        "entityResolution",
                                distinct(
                                        "SELECT DISTINCT algorithm_version "
                                                + "FROM mention_entity_resolution_runs WHERE mention_id IN (:ids)",
                                        t.mentions()),
                        "progressionPolicy",
                                distinct(
                                        "SELECT DISTINCT policy_version "
                                                + "FROM event_mention_progression_decisions WHERE mention_id IN (:ids)",
                                        t.mentions()),
                        "resolutionPolicy",
                                distinct(
                                        "SELECT DISTINCT resolution_policy_version "
                                                + "FROM event_resolution_decisions WHERE mention_id IN (:ids)",
                                        t.mentions()),
                        "resolutionProcessing",
                                distinct(
                                        "SELECT DISTINCT processing_version "
                                                + "FROM event_resolution_decisions WHERE mention_id IN (:ids)",
                                        t.mentions())));
        manifest.put(
                "providerUsage",
                Map.of(
                        "before",
                        usageBefore,
                        "after",
                        usageAfter,
                        "budgetUsd",
                        Double.parseDouble(settings.get("budgetUsd"))));
        manifest.put("correlation_id", main == null ? null : main.correlationId());
        manifest.put("ingestion_run_id", main == null ? null : main.runId());
        manifest.put("article_ids", t.articles());
        manifest.put("extraction_run_ids", t.extractionRuns());
        manifest.put("mention_ids", t.mentions());
        manifest.put("resolution_decision_ids", t.decisions());
        manifest.put("event_ids", t.events());
        manifest.put("result", verdict);
        manifest.put("reasons", reasons);
        manifest.put("limitations", limitations);
        write("manifest.json", manifest);
    }

    private void writeReadme(
            String runId,
            Map<String, String> settings,
            List<Map<String, Object>> attempts,
            Attempt main,
            Trace t,
            Map<String, Long> before,
            Map<String, Long> after,
            Map<String, Object> redelivery,
            Map<String, Object> repeat,
            Map<String, Object> usageBefore,
            Map<String, Object> usageAfter,
            String verdict,
            List<String> reasons)
            throws Exception {
        var md = new StringBuilder();
        md.append("# Day 17 live run: Google News RSS → canonical Event\n\n");
        md.append("**Result: ").append(verdict).append("**\n\n");
        md.append("## 1. Environment\n\n");
        md.append("| Item | Value |\n|---|---|\n");
        md.append("| Evidence run | `").append(runId).append("` |\n");
        md.append("| Date (UTC) | ").append(Instant.now()).append(" |\n");
        md.append("| Commit | `")
                .append(git("rev-parse", "HEAD"))
                .append("` (dirty: ")
                .append(!git("status", "--porcelain").isBlank())
                .append(") |\n");
        md.append("| Java / Spring Boot | ")
                .append(System.getProperty("java.version"))
                .append(" / ")
                .append(SpringBootVersion.getVersion())
                .append(" |\n");
        md.append("| Profile | ").append(settings.get("profile")).append(" |\n");
        md.append("| Extraction | openrouter `")
                .append(settings.get("extractionModel"))
                .append("` |\n");
        md.append("| Embedding | openrouter `")
                .append(settings.get("embeddingModel"))
                .append("` (")
                .append(settings.get("embeddingDimensions"))
                .append(" dims, version `")
                .append(settings.get("embeddingModelVersion"))
                .append("`) |\n");
        md.append("| Max articles per run | ")
                .append(settings.get("maxArticles"))
                .append(" |\n\n");
        md.append("## 2. Command (no secrets)\n\n```bash\n")
                .append("CHAINNEWS_DAY17_LIVE_IT=true ./gradlew integrationTest "
                        + "--tests 'dev.vlfors.chainnews.GoogleNewsToCanonicalEventLiveIT'\n```\n\n");
        md.append("## 3. Ingestion attempts\n\n| # | Query | HTTP | Run | Stored articles |\n|---|---|---|---|---|\n");
        for (var attempt : attempts) {
            md.append("| ")
                    .append(attempt.get("attempt"))
                    .append(" | `")
                    .append(attempt.get("query"))
                    .append("` | ")
                    .append(attempt.get("httpStatus"))
                    .append(" | `")
                    .append(attempt.get("ingestionRunId"))
                    .append("` | ")
                    .append(attempt.get("storedArticles"))
                    .append(" |\n");
        }
        md.append("\n## 4. Timeline\n\n| UTC | Stage |\n|---|---|\n");
        for (var entry : timeline) {
            md.append("| ")
                    .append(entry.get("at"))
                    .append(" | ")
                    .append(entry.get("stage"))
                    .append(" |\n");
        }
        md.append("\n## 5. Row counts before/after\n\n| Table | Before | After |\n|---|---:|---:|\n");
        for (var table : before.keySet()) {
            md.append("| `")
                    .append(table)
                    .append("` | ")
                    .append(before.get(table))
                    .append(" | ")
                    .append(after.get(table))
                    .append(" |\n");
        }
        md.append("\n## 6. Article → EventMention → Decision → Event\n\n");
        md.append("| Article | Mention | Type | Modality | Progression | Outcome | Reason | Event |\n");
        md.append("|---|---|---|---|---|---|---|---|\n");
        if (!t.mentions().isEmpty()) {
            db.sql("""
                            SELECT a.title, m.id, m.event_type, m.modality,
                                   p.disposition, d.outcome, d.reason, d.resolved_event_id
                            FROM event_mentions m
                            JOIN event_extraction_runs r ON r.id = m.extraction_run_id
                            JOIN articles a ON a.id = r.article_id
                            LEFT JOIN event_mention_progression_decisions p ON p.mention_id = m.id
                            LEFT JOIN LATERAL (
                                SELECT * FROM event_resolution_decisions x
                                WHERE x.mention_id = m.id ORDER BY x.created_at DESC LIMIT 1
                            ) d ON TRUE
                            WHERE m.id IN (:ids)
                            ORDER BY a.title, m.mention_index
                            """)
                    .param("ids", t.mentions())
                    .query((row, n) -> "| " + cell(row.getString("title")) + " | `"
                            + row.getString("id").substring(0, 8) + "` | " + row.getString("event_type")
                            + " | " + row.getString("modality") + " | " + row.getString("disposition")
                            + " | " + row.getString("outcome") + " | " + row.getString("reason")
                            + " | "
                            + (row.getString("resolved_event_id") == null
                                    ? ""
                                    : "`" + row.getString("resolved_event_id").substring(0, 8) + "`")
                            + " |\n")
                    .list()
                    .forEach(md::append);
        }
        md.append("\n## 7. Outcomes and reason codes\n\n| Outcome | Reason | Count |\n|---|---|---:|\n");
        if (!t.mentions().isEmpty()) {
            db.sql("""
                            SELECT outcome, reason, COUNT(*) AS n FROM event_resolution_decisions
                            WHERE mention_id IN (:ids) GROUP BY 1, 2 ORDER BY 1, 2
                            """)
                    .param("ids", t.mentions())
                    .query((row, n) -> "| " + row.getString("outcome") + " | " + row.getString("reason") + " | "
                            + row.getLong("n") + " |\n")
                    .list()
                    .forEach(md::append);
            db.sql("""
                            SELECT disposition, COUNT(*) AS n FROM event_mention_progression_decisions
                            WHERE mention_id IN (:ids) AND disposition = 'RETAIN_ONLY' GROUP BY 1
                            """)
                    .param("ids", t.mentions())
                    .query((row, n) -> "| (progression) | RETAIN_ONLY | " + row.getLong("n") + " |\n")
                    .list()
                    .forEach(md::append);
        }
        md.append("\n## 8. Idempotency\n\n");
        md.append("- IT-02 (redelivery of `news.received`): ")
                .append(redelivery.get("passed"))
                .append(" — ")
                .append(json.writeValueAsString(redelivery).replace("\n", " "))
                .append("\n");
        md.append("- IT-03 (repeated ingestion): ")
                .append(repeat.get("passed"))
                .append(" — ")
                .append(json.writeValueAsString(repeat).replace("\n", " "))
                .append("\n\n");
        md.append("## 9. Errors, retries, DLT, skipped articles\n\n");
        if (main != null) {
            db.sql("""
                            SELECT outcome, error_code, COUNT(*) AS n FROM article_deliveries
                            WHERE ingestion_run_id = :id GROUP BY 1, 2 ORDER BY 1, 2
                            """)
                    .param("id", main.runId())
                    .query((row, n) -> "- deliveries " + row.getString("outcome")
                            + (row.getString("error_code") == null ? "" : " / " + row.getString("error_code"))
                            + ": " + row.getLong("n") + "\n")
                    .list()
                    .forEach(md::append);
            md.append("- article processing states: ")
                    .append(db.sql("""
                            SELECT string_agg(processing_state || '=' || n, ', ' ORDER BY processing_state)
                            FROM (SELECT processing_state, COUNT(*) n FROM articles
                                  WHERE id IN (:ids) GROUP BY 1) s
                            """)
                            .param("ids", nonEmpty(t.articles()))
                            .query(String.class)
                            .single())
                    .append("\n");
            md.append("- outbox events with retries: ")
                    .append(count(
                            "SELECT COUNT(*) FROM outbox_events WHERE attempt_count > 1 AND (aggregate_id IN (:ids))",
                            Stream.concat(t.articles().stream(), t.mentions().stream())
                                    .toList()))
                    .append("\n");
        }
        md.append("- DLT records since start: ")
                .append(readArray("kafka/dead-letter-records.json").size())
                .append("\n");
        md.append("- OpenRouter usage before/after (USD): ")
                .append(usageBefore.get("usage"))
                .append(" → ")
                .append(usageAfter.get("usage"))
                .append("\n\n");
        md.append("## 10. Verdict\n\n**").append(verdict).append("**\n\n");
        reasons.forEach(r -> md.append("- ").append(r).append("\n"));
        if (!limitations.isEmpty()) {
            md.append("\n### Known limitations\n\n");
            limitations.forEach(l -> md.append("- ").append(l).append("\n"));
        }
        md.append("\n## 11. Evidence files\n\n");
        try (var files = Files.walk(reportDir)) {
            files.filter(Files::isRegularFile)
                    .map(p -> reportDir.relativize(p).toString())
                    .sorted()
                    .forEach(p -> md.append("- [")
                            .append(p)
                            .append("](")
                            .append(p.replace(" ", "%20"))
                            .append(")\n"));
        }
        md.append("- [manifest.json](manifest.json) (includes SHA-256 of each file)\n");
        Files.writeString(reportDir.resolve("README.md"), md.toString());
    }

    private void verifyManifestIds(Trace t) throws IOException {
        var checks = Map.of(
                "db/articles.json", t.articles(),
                "db/event_extraction_runs.json", t.extractionRuns(),
                "db/event_mentions.json", t.mentions(),
                "db/event_resolution_decisions.json", t.decisions(),
                "db/events.json", t.events());
        for (var entry : checks.entrySet()) {
            var text = Files.readString(reportDir.resolve(entry.getKey()));
            for (var id : entry.getValue()) {
                assertThat(text).as(entry.getKey() + " contains " + id).contains(id.toString());
            }
        }
    }

    private void writeHashes() throws Exception {
        var manifest =
                (ObjectNode) json.readTree(reportDir.resolve("manifest.json").toFile());
        var hashes = manifest.putObject("sha256");
        try (var files = Files.walk(reportDir)) {
            for (var file : files.filter(Files::isRegularFile).sorted().toList()) {
                var name = reportDir.relativize(file).toString();
                if (!name.equals("manifest.json")) {
                    hashes.put(
                            name,
                            HexFormat.of()
                                    .formatHex(
                                            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))));
                }
            }
        }
        json.writeValue(reportDir.resolve("manifest.json").toFile(), manifest);
    }

    private void redactAll() throws IOException {
        try (var files = Files.walk(reportDir)) {
            for (var file : files.filter(Files::isRegularFile).toList()) {
                var text = Files.readString(file);
                var redacted = text.replace(apiKey, REDACTED)
                        .replaceAll("(?i)(Authorization\"?\\s*[:=]\\s*\"?)(Bearer\\s+)?[^\"\\s,]+", "$1" + REDACTED)
                        .replaceAll("(?i)(password=)[^&\\s\"]+", "$1" + REDACTED);
                if (!redacted.equals(text)) {
                    Files.writeString(file, redacted);
                }
            }
        }
    }

    // ---------------------------------------------------------------- provider usage

    private Map<String, Object> openRouterUsage() {
        try {
            var response = http.send(
                    HttpRequest.newBuilder(URI.create(
                                    env("CHAINNEWS_OPENROUTER_BASE_URL", "https://openrouter.ai/api/v1") + "/key"))
                            .header("Authorization", "Bearer " + apiKey)
                            .timeout(Duration.ofSeconds(20))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            var data = json.readTree(response.body()).path("data");
            var usage = new LinkedHashMap<String, Object>();
            usage.put("at", Instant.now().toString());
            usage.put("usage", data.path("usage").asDouble());
            usage.put(
                    "limitRemaining",
                    data.path("limit_remaining").isNull()
                            ? null
                            : data.path("limit_remaining").asDouble());
            return usage;
        } catch (Exception exception) {
            return Map.of(
                    "at",
                    Instant.now().toString(),
                    "error",
                    exception.getClass().getSimpleName());
        }
    }

    private boolean budgetExceeded(Map<String, Object> before, Map<String, String> settings) {
        if (!(before.get("usage") instanceof Double start)) {
            return false;
        }
        var now = openRouterUsage();
        if (!(now.get("usage") instanceof Double current)) {
            return false;
        }
        var spent = current - start;
        if (spent >= Double.parseDouble(settings.get("budgetUsd"))) {
            mark("budget exceeded", Map.of("spentUsd", spent));
            return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- helpers

    private Map<String, Long> tableCounts() {
        var counts = new LinkedHashMap<String, Long>();
        for (var table : List.of(
                "ingestion_runs",
                "articles",
                "article_deliveries",
                "outbox_events",
                "consumer_inbox",
                "event_extraction_runs",
                "event_mentions",
                "event_mention_progression_decisions",
                "event_mention_normalizations",
                "mention_entity_resolution_runs",
                "event_mention_embeddings",
                "event_resolution_decisions",
                "event_mention_assignments",
                "events",
                "event_constraint_snapshots",
                "entities")) {
            counts.put(
                    table,
                    db.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single());
        }
        return counts;
    }

    private void dump(String table, String select, String orderBy, Map<String, List<UUID>> params) throws IOException {
        var spec = db.sql("SELECT COALESCE(jsonb_agg(to_jsonb(x) ORDER BY " + orderBy + "), '[]'::jsonb)::text FROM ("
                + select + ") x");
        for (var param : params.entrySet()) {
            spec = spec.param(param.getKey(), param.getValue());
        }
        write("db/" + table + ".json", json.readTree(spec.query(String.class).single()));
    }

    private JsonNode jsonRow(String select, UUID id) {
        return json.readTree(db.sql("SELECT to_jsonb(x)::text FROM (" + select + ") x")
                .param("id", id)
                .query(String.class)
                .single());
    }

    private List<UUID> uuids(String sql, List<UUID> ids) {
        return db.sql(sql).param("ids", nonEmpty(ids)).query(UUID.class).list();
    }

    private List<String> distinct(String sql, List<UUID> ids) {
        return db.sql(sql).param("ids", nonEmpty(ids)).query(String.class).list();
    }

    private long count(String sql, List<UUID> ids) {
        return db.sql(sql).param("ids", nonEmpty(ids)).query(Long.class).single();
    }

    /** {@code IN ()} is invalid SQL; a random UUID matches nothing. */
    private static List<UUID> nonEmpty(List<UUID> ids) {
        return ids.isEmpty() ? List.of(UUID.randomUUID()) : ids;
    }

    private ArrayNode readArray(String name) {
        try {
            return (ArrayNode) json.readTree(reportDir.resolve(name).toFile());
        } catch (Exception exception) {
            return json.createArrayNode();
        }
    }

    private JsonNode parseOrText(String body) {
        try {
            return json.readTree(body);
        } catch (Exception exception) {
            return json.getNodeFactory().textNode(body);
        }
    }

    private void write(String name, Object value) throws IOException {
        var file = reportDir.resolve(name);
        Files.createDirectories(file.getParent());
        json.writeValue(file.toFile(), value);
    }

    private void mark(String stage, Map<String, ?> details) {
        var entry = new LinkedHashMap<String, Object>();
        entry.put("at", Instant.now().toString());
        entry.put("stage", stage);
        entry.put("details", details);
        timeline.add(entry);
        System.out.println("[day17] " + entry);
    }

    private void await(String what, Duration timeout, Supplier<Boolean> condition) throws InterruptedException {
        var deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            if (Boolean.TRUE.equals(condition.get())) {
                return;
            }
            Thread.sleep(POLL);
        }
        throw new AssertionError("Timed out waiting for " + what);
    }

    private Properties producerProperties() {
        var properties = new Properties();
        properties.put(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, env("CHAINNEWS_KAFKA_BOOTSTRAP_SERVERS", "localhost:9092"));
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        return properties;
    }

    private static String git(String... args) throws Exception {
        var command = new ArrayList<String>();
        command.add("git");
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        var output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        process.waitFor();
        return output.strip();
    }

    private static String cell(String value) {
        var text = value == null ? "" : value.replace("|", "\\|");
        return text.length() > 60 ? text.substring(0, 57) + "..." : text;
    }

    private static String env(String name, String fallback) {
        var value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private record Trace(
            List<UUID> ingestionRuns,
            List<UUID> articles,
            List<UUID> extractionRuns,
            List<UUID> mentions,
            List<UUID> decisions,
            List<UUID> events) {}

    private static final class Attempt {
        private final int number;
        private final String query;
        private final UUID runId;
        private final UUID correlationId;
        private final int httpStatus;
        private final List<UUID> articleIds;
        private UUID firstEvent;
        private boolean budgetExceeded;

        private Attempt(
                int number, String query, UUID runId, UUID correlationId, int httpStatus, List<UUID> articleIds) {
            this.number = number;
            this.query = query;
            this.runId = runId;
            this.correlationId = correlationId;
            this.httpStatus = httpStatus;
            this.articleIds = articleIds;
        }

        String query() {
            return query;
        }

        UUID runId() {
            return runId;
        }

        UUID correlationId() {
            return correlationId;
        }

        List<UUID> articleIds() {
            return articleIds;
        }

        Map<String, Object> summary() {
            var summary = new LinkedHashMap<String, Object>();
            summary.put("attempt", number);
            summary.put("query", query);
            summary.put("httpStatus", httpStatus);
            summary.put("ingestionRunId", runId);
            summary.put("correlationId", correlationId);
            summary.put("storedArticles", articleIds.size());
            return summary;
        }
    }
}
