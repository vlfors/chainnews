package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.internal.adapter.llm.EventExtractionResponseDecoder;
import dev.vlfors.chainnews.events.internal.application.entity.CanonicalEntityType;
import dev.vlfors.chainnews.events.internal.application.entity.RegisterCanonicalEntity;
import dev.vlfors.chainnews.events.internal.application.entity.RegisterCanonicalEntityCommand;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleForExtraction;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegment;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractor;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractorMetadata;
import dev.vlfors.chainnews.ingestion.internal.adapter.persistence.JdbcIngestionRunStore;
import dev.vlfors.chainnews.ingestion.internal.adapter.persistence.JdbcNewsSourceRepository;
import dev.vlfors.chainnews.ingestion.internal.application.IngestArticle;
import dev.vlfors.chainnews.ingestion.internal.application.port.FetchedArticle;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceDefinition;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceType;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsArticle;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SpringBootTest(
        properties = {
            "chainnews.test.external-stack=false",
            "chainnews.causality.enabled=false",
            "chainnews.events.extraction.enabled=true",
            "chainnews.events.extraction.model=offline-response",
            "chainnews.events.embedding.enabled=true",
            "chainnews.events.embedding.provider=ollama",
            "chainnews.events.embedding.model=offline-vector",
            "chainnews.events.embedding.model-version=offline-vector-v1",
            "chainnews.events.embedding.expected-dimensions=3",
            "chainnews.events.resolution.reconciliation-enabled=false",
            "chainnews.ingestion.outbox.enabled=true",
            "chainnews.ingestion.outbox.poll-interval=250ms"
        })
@Import({TestcontainersConfiguration.class, EpisodeReferenceWorkflowIT.OfflineEmbedding.class})
@ActiveProfiles("test")
class EpisodeReferenceWorkflowIT {
    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JdbcNewsSourceRepository sources;

    @Autowired
    private JdbcIngestionRunStore runs;

    @Autowired
    private IngestArticle ingest;

    @Autowired
    private RegisterCanonicalEntity entities;

    @Autowired
    private EventExtractionResponseDecoder decoder;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private Driver neo4j;

    @MockitoBean
    private EventExtractor extractor;

    // Synthetic articles exercise direct and cross-sentence references, including invalid proposals.
    private static final String SEPOLIA =
            "On October 6, the Rivergate network upgrade went live on Sepolia.";
    private static final String HOODI =
            "The Rivergate network upgrade is scheduled to activate on Hoodi on December 15, 2026.";
    private static final String HOODI_CONTEXT = "Testers must verify the new build before activation.";
    private static final String PRICE =
            "On December 1, Bitcoin rose back above $36,000, reaching about $37,000 by noon.";
    private static final String SCARE = "When the exchange withdrew its outage alert, the scare faded.";
    private static final String BANKS =
            "A bank needs approval from the central bank to offer domestic custody services.";
    private static final String FOREIGN_CLIENTS = "Offering custody abroad requires separate approval.";
    private static final String RESERVES =
            "Finance minister Elise Rowan said on Tuesday that the reserve fund would hold only bonds.";
    private static final String RESERVES_CONTEXT = "She confirmed that there are no plans to diversify the fund.";

    @Test
    void syntheticArticlesFollowTheOrdinaryIngestResolutionAndProjectionWorkflow() throws Exception {
        List<SampleArticle> articles;
        try (var resource = getClass().getResourceAsStream("/synthetic-episode-references.json")) {
            articles = List.of(json.readValue(Objects.requireNonNull(resource), SampleArticle[].class));
        }
        var topics = articles.stream().collect(Collectors.toMap(SampleArticle::title, SampleArticle::topic));
        register(CanonicalEntityType.PRODUCT, "Rivergate network upgrade");
        register(CanonicalEntityType.ASSET, "Bitcoin");
        register(CanonicalEntityType.PERSON, "Elise Rowan");
        when(extractor.metadata())
                .thenReturn(new EventExtractorMetadata("offline-episode-replay", "v1", "v1", "offline-response", "v1"));
        when(extractor.repairRequiredRolesWithUsage(any(), any(), any(), any()))
                .thenReturn(new EventExtractor.RepairResponse(List.of(), null));
        when(extractor.extract(any(), any())).thenAnswer(invocation -> {
            var article = invocation.<ArticleForExtraction>getArgument(0);
            return decoder.decode(response(topics.get(article.title()), invocation.getArgument(1)));
        });

        articles.forEach(this::ingest);

        await().atMost(Duration.ofSeconds(65)).untilAsserted(() -> {
            var hoodi = eventOf("Hoodi activation scheduled");
            assertThat(hoodi).isEqualTo(eventOf("before activation"));
            assertThat(eventOf("Sepolia activation")).isNotEqualTo(hoodi);
            var climb = eventOf("Bitcoin rebound");
            assertThat(climb).isEqualTo(eventOf("reaching about $37,000"));
            assertThat(argumentsOf("the scare faded")).isEqualTo(0);
            assertThat(argumentsOf("separate approval")).isEqualTo(1);
            assertThat(eventOfOrNull("the scare faded")).isNotEqualTo(climb);
            assertThat(jdbc.sql("""
                    SELECT count(DISTINCT m.statement) FROM event_mentions m
                    JOIN event_resolution_decisions d ON d.mention_id=m.id
                    WHERE m.statement IN ('domestic custody approval', 'separate approval')
                    """).query(Long.class).single()).isEqualTo(2);
            var domestic = eventOfOrNull("domestic custody approval");
            assertThat(domestic == null || !domestic.equals(eventOfOrNull("separate approval")))
                    .as("separate regulatory approval cannot share the domestic approval's canonical Event")
                    .isTrue();
            var reserves = eventOf("finance minister's reserve statement");
            assertThat(reserves).isEqualTo(eventOf("there are no plans to diversify the fund"));
            assertThat(reserves).isEqualTo(eventOf("reserve statement reported by the second publisher"));
            assertProjected(List.of(hoodi, climb, reserves));
        });
        assertThat(jdbc.sql("SELECT count(*) FROM paid_budget_attempts")
                        .query(Long.class)
                        .single())
                .isZero();
    }

    private String response(String topic, List<ArticleSegment> segments) {
        var root = json.createObjectNode();
        var output = root.putArray("eventMentions");
        switch (topic) {
            case "upgrade" -> {
                var earlier = segment(segments, SEPOLIA);
                var plan = segment(segments, HOODI);
                var reference = segment(segments, HOODI_CONTEXT);
                var past = output.addObject();
                mention(
                        past,
                        "E1",
                        "NETWORK_UPGRADE_ACTIVATION",
                        "TECHNOLOGY_UPDATE",
                        "Sepolia activation",
                        "OCCURRED",
                        "went live",
                        earlier,
                        earlier);
                argument(past, "PRODUCT", "Rivergate network upgrade", earlier);
                time(past, "October 6", "2026-10-06", earlier);
                var anchor = output.addObject();
                mention(
                        anchor,
                        "E2",
                        "NETWORK_UPGRADE_ACTIVATION",
                        "TECHNOLOGY_UPDATE",
                        "Hoodi activation scheduled",
                        "PLANNED",
                        "scheduled to activate",
                        plan,
                        plan);
                argument(anchor, "PRODUCT", "Rivergate network upgrade", plan);
                time(anchor, "December 15, 2026", "2026-12-15", plan);
                var referring = output.addObject();
                mention(
                        referring,
                        "E3",
                        "NETWORK_UPGRADE_ACTIVATION",
                        "TECHNOLOGY_UPDATE",
                        "before activation",
                        "PLANNED",
                        "before activation",
                        reference,
                        plan);
                reference(referring, "E2", HOODI, "before activation");
            }
            case "market" -> {
                var first = segment(segments, PRICE);
                var last = segment(segments, SCARE);
                var anchor = output.addObject();
                mention(
                        anchor,
                        "E1",
                        "BITCOIN_REBOUND",
                        "MARKET_MOVEMENT",
                        "Bitcoin rebound",
                        "OCCURRED",
                        "rose back above",
                        first,
                        first);
                argument(anchor, "ASSET", "Bitcoin", first);
                time(anchor, "December 1", "2026-12-01", first);
                var referring = output.addObject();
                mention(
                        referring,
                        "E2",
                        "BITCOIN_REBOUND",
                        "MARKET_MOVEMENT",
                        "reaching about $37,000",
                        "OCCURRED",
                        "reaching",
                        first,
                        first);
                reference(referring, "E1", "On December 1, Bitcoin rose back above $36,000", "reaching about $37,000");
                var scare = output.addObject();
                mention(
                        scare,
                        "E3",
                        "ENCRYPTION_SCARE_FADED",
                        null,
                        "the scare faded",
                        "OCCURRED",
                        "the scare faded",
                        last,
                        first);
                reference(scare, "E1", "On December 1, Bitcoin rose back above $36,000", "the scare faded");
            }
            case "regulation" -> {
                var bank = segment(segments, BANKS);
                var foreign = segment(segments, FOREIGN_CLIENTS);
                var anchor = output.addObject();
                mention(
                        anchor,
                        "E1",
                        "BANK_CUSTODY_APPROVAL",
                        "REGULATORY_PROPOSAL",
                        "domestic custody approval",
                        "PLANNED",
                        "approval",
                        bank,
                        bank);
                argument(anchor, "AUTHORITY", "central bank", bank);
                argument(anchor, "SUBJECT", "A bank", bank);
                var referring = output.addObject();
                mention(
                        referring,
                        "E2",
                        "BANK_CUSTODY_APPROVAL",
                        "REGULATORY_PROPOSAL",
                        "separate approval",
                        "PLANNED",
                        "separate approval",
                        foreign,
                        bank);
                argument(referring, "SUBJECT", "Offering custody abroad", foreign);
                reference(referring, "E1", BANKS, FOREIGN_CLIENTS);
            }
            case "reserves" -> {
                var first = segment(segments, RESERVES);
                var next = segment(segments, RESERVES_CONTEXT);
                var anchor = output.addObject();
                mention(
                        anchor,
                        "E1",
                        "RESERVE_POLICY_STATEMENT",
                        "PUBLIC_STATEMENT",
                        "finance minister's reserve statement",
                        "OCCURRED",
                        "said on Tuesday",
                        first,
                        first);
                argument(anchor, "EXECUTIVE", "Elise Rowan", first);
                time(anchor, "Tuesday", "2026-12-01", first);
                var referring = output.addObject();
                mention(
                        referring,
                        "E2",
                        "RESERVE_POLICY_STATEMENT",
                        "PUBLIC_STATEMENT",
                        "there are no plans to diversify the fund",
                        "OCCURRED",
                        "there are no plans",
                        next,
                        first);
                reference(referring, "E1", RESERVES, RESERVES_CONTEXT);
            }
            case "reserves-second-source" -> {
                var where = segment(segments, "Elise Rowan has said");
                var date = segment(segments, "Dec. 1");
                var report = output.addObject();
                mention(
                        report,
                        "E1",
                        "RESERVE_POLICY_STATEMENT",
                        "PUBLIC_STATEMENT",
                        "reserve statement reported by the second publisher",
                        "OCCURRED",
                        "has said",
                        where,
                        date);
                argument(report, "EXECUTIVE", "Elise Rowan", where);
                time(report, "Dec. 1", "2026-12-01", date);
            }
            default -> throw new IllegalArgumentException("Unknown offline article: " + topic);
        }
        return json.writeValueAsString(root);
    }

    private static void mention(
            ObjectNode node,
            String key,
            String label,
            String type,
            String statement,
            String modality,
            String trigger,
            String where,
            String context) {
        node.put("key", key)
                .put("rawTypeLabel", label)
                .put("canonicalType", type)
                .put("statement", statement)
                .put("modality", modality);
        node.putObject("trigger").put("text", trigger).put("segmentId", where);
        node.putArray("arguments");
        node.putObject("time")
                .put("kind", "UNKNOWN")
                .put("granularity", "UNKNOWN")
                .putNull("expression")
                .putNull("start")
                .putNull("end")
                .putNull("segmentId");
        var evidence = node.putArray("evidence");
        evidence.addObject().put("segmentId", where);
        if (!where.equals(context)) evidence.addObject().put("segmentId", context);
    }

    private static void reference(ObjectNode node, String key, String anchor, String referring) {
        node.putObject("episodeReference")
                .put("anchorKey", key)
                .put("anchorQuote", anchor)
                .put("referenceQuote", referring);
    }

    private static void argument(ObjectNode node, String role, String value, String segment) {
        node.withArray("arguments")
                .addObject()
                .put("rawRoleLabel", role)
                .put("canonicalRole", role)
                .put("value", value)
                .put("segmentId", segment);
    }

    private static void time(ObjectNode node, String expression, String start, String segment) {
        node.putObject("time")
                .put("kind", "EXACT")
                .put("granularity", "DAY")
                .put("expression", expression)
                .put("start", start)
                .putNull("end")
                .put("segmentId", segment);
    }

    private static String segment(List<ArticleSegment> segments, String quote) {
        return segments.stream()
                .filter(segment -> segment.text().contains(quote))
                .map(ArticleSegment::id)
                .findFirst()
                .orElseThrow(() -> new AssertionError("Sample quote did not segment as expected: " + quote));
    }

    private void register(CanonicalEntityType type, String name) {
        entities.execute(new RegisterCanonicalEntityCommand(UUID.randomUUID(), type, name, Set.of()));
    }

    private void ingest(SampleArticle article) {
        assertThat(ValidationFingerprint.sha256(article.content()))
                .as("synthetic article %s", article.index())
                .isEqualTo(article.contentSha256());
        var source = sources.registerAndRequireEnabled(new NewsSourceDefinition(
                "episode-reference-" + article.topic(), article.title(), NewsSourceType.GOOGLE_NEWS_RSS));
        var correlation = UUID.randomUUID();
        var run = runs.start(source, NewsQuery.us(article.topic()), correlation);
        var uri = URI.create(article.canonicalUrl());
        ingest.execute(
                source,
                run,
                correlation,
                FetchedArticle.withoutPayload(new NewsArticle(
                        article.topic(),
                        uri,
                        uri,
                        article.title(),
                        article.publisher(),
                        article.publishedAt(),
                        article.content(),
                        "en")));
        runs.complete(run, 1, 1, 0, 0);
    }

    private record SampleArticle(
            String topic,
            int index,
            String title,
            Instant publishedAt,
            String publisher,
            String canonicalUrl,
            String content,
            String contentSha256) {}

    private UUID eventOf(String statement) {
        var event = eventOfOrNull(statement);
        assertThat(event).as("active canonical Event for %s", statement).isNotNull();
        return event;
    }

    private UUID eventOfOrNull(String statement) {
        return jdbc.sql("""
                SELECT a.event_id FROM event_mentions m
                JOIN event_mention_assignments a ON a.mention_id=m.id AND a.active
                WHERE m.statement=:statement
                """)
                .param("statement", statement)
                .query(UUID.class)
                .optional()
                .orElse(null);
    }

    private int argumentsOf(String statement) {
        var count = jdbc.sql("SELECT jsonb_array_length(arguments) FROM event_mentions WHERE statement=:statement")
                .param("statement", statement)
                .query(Integer.class)
                .optional();
        assertThat(count).as("extracted %s", statement).isPresent();
        return count.orElseThrow();
    }

    private void assertProjected(List<UUID> events) {
        try (var session = neo4j.session()) {
            assertThat(session.run(
                                    "MATCH (e:Event) WHERE e.eventId IN $ids RETURN count(e) AS n",
                                    Map.of(
                                            "ids",
                                            events.stream().map(UUID::toString).toList()))
                            .single()
                            .get("n")
                            .asLong())
                    .isEqualTo(events.size());
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class OfflineEmbedding {
        @Bean
        @Primary
        EmbeddingModel embeddingModel() {
            var model = mock(EmbeddingModel.class);
            when(model.call(any(EmbeddingRequest.class)))
                    .thenReturn(new EmbeddingResponse(List.of(new Embedding(new float[] {1F, 0F, 0F}, 0))));
            return model;
        }
    }
}
