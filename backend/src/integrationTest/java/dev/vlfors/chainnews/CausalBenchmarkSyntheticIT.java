package dev.vlfors.chainnews;

import dev.vlfors.chainnews.candidates.targetrefresh.CandidateTargetRefresh;
import dev.vlfors.chainnews.ingestion.internal.adapter.persistence.JdbcIngestionRunStore;
import dev.vlfors.chainnews.ingestion.internal.adapter.persistence.JdbcNewsSourceRepository;
import dev.vlfors.chainnews.ingestion.internal.application.IngestArticle;
import dev.vlfors.chainnews.ingestion.internal.application.port.FetchedArticle;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceDefinition;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceType;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsArticle;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.neo4j.driver.Driver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Free gate for candidate deduplication and the explicit open-endpoint pipeline. Scripted providers only:
 * no OpenRouter client and no network spend. Bounded review repair is covered by the focused adjudicator test.
 */
@SpringBootTest(
        properties = {
            "chainnews.ingestion.outbox.enabled=true",
            "chainnews.events.extraction.enabled=true",
            "chainnews.events.extraction.model=simulated-extractor",
            "chainnews.events.extraction.propositions-v2-enabled=true",
            "chainnews.events.embedding.enabled=true",
            "chainnews.events.embedding.provider=ollama",
            "chainnews.events.embedding.model=simulated-embedding",
            "chainnews.events.embedding.model-version=simulated-1",
            "chainnews.events.embedding.expected-dimensions=8",
            "chainnews.causality.adjudication-enabled=true",
            "chainnews.causality.adjudication-shadow-mode=true",
            "chainnews.causality.final-verdict-v2-enabled=true",
            "chainnews.causality.standard-model-route=simulated-luna",
            "chainnews.causality.terra-model-route=simulated-terra",
            "chainnews.causality.sol-model-route=simulated-sol",
            "chainnews.validation.final-verdict-v2-enabled=true",
            "chainnews.candidates.proposition-v2-enabled=true",
            "chainnews.candidates.semantic-open-endpoints-enabled=false",
            "chainnews.candidates.impact-exposure-enabled=true",
            "chainnews.candidates.impact-exposure-quota=5",
            "chainnews.candidates.worker-delay=PT1S",
            "chainnews.causality.worker-delay=PT1S",
            "chainnews.causality.group-quiet-period=PT5S",
            "chainnews.causality.group-max-wait=PT30S",
            "chainnews.causality.review-retry-base-delay=PT1S",
            "chainnews.causality.review-retry-max-delay=PT2S"
        })
@Import({TestcontainersConfiguration.class, CausalBenchmarkSyntheticIT.SimulatedProviders.class})
@ActiveProfiles("test")
class CausalBenchmarkSyntheticIT {

    private static final Duration WAIT = Duration.ofSeconds(90);

    @Autowired
    JdbcNewsSourceRepository sources;

    @Autowired
    JdbcIngestionRunStore runs;

    @Autowired
    IngestArticle ingestArticle;

    @Autowired
    JdbcClient db;

    @Autowired
    SimulatedChatModel chat;

    @Autowired
    CandidateTargetRefresh targetRefresh;

    @Autowired
    ApplicationContext context;

    @Autowired
    Driver neo4j;

    @Test
    void scriptedOpenPipelineEndsIdleWithoutPublishingUnsupportedRelation() throws Exception {
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        var sourceId = sources.registerAndRequireEnabled(
                new NewsSourceDefinition("synthetic-flow-" + suffix, "Synthetic flow", NewsSourceType.GOOGLE_NEWS_RSS));
        var runId = runs.start(sourceId, NewsQuery.us("synthetic " + suffix), UUID.randomUUID());
        var supply = "Saudi Arabia cut Arab Light supply " + suffix + ".";
        var cause = "Arab Light supply " + suffix + " was discussed";
        var market = "Brent " + suffix + " rose.";
        var link = cause + " and " + market;
        ingest(sourceId, runId, suffix, "supply-cut", supply, "PRODUCTION_CHANGE", supply, null);
        // Resolve the supply event before the second article refers to it.
        await("initial supply event assignment")
                .atMost(WAIT)
                .until(() -> query("SELECT count(*) FROM event_mention_assignments WHERE active") > 0);
        ingest(sourceId, runId, suffix, "brent-link", link, "PRODUCTION_CHANGE", cause, market);
        runs.complete(runId, 2, 2, 0, 0);

        await("open hypothesis review and candidate processing")
                .atMost(WAIT)
                .pollInterval(Duration.ofMillis(500))
                .untilAsserted(() -> {
                    assertThat(count("event_resolution_decisions")).isGreaterThanOrEqualTo(3);
                    assertThat(count("causal_open_model_reviews"))
                            .as("scripted stages %s counts %s last=%s", chat.stages(), counts(), chat.lastFailure())
                            .isPositive();
                    assertThat(query("""
                            SELECT count(*) FROM candidate_target_state
                            WHERE dirty_revision > processed_revision
                            """)).isZero();
                });

        assertThat(chat.stages())
                .as("scripted stages %s counts %s last=%s", chat.stages(), counts(), chat.lastFailure())
                .contains("extraction", "proposition", "analysis", "review");
        assertThat(count("event_extraction_runs")).isEqualTo(2);
        assertThat(count("event_mentions")).isEqualTo(3);
        assertThat(count("event_mention_embeddings")).isEqualTo(3);
        assertThat(count("causal_candidates")).isGreaterThanOrEqualTo(1);
        assertThat(count("causal_open_hypothesis_assessments")).isGreaterThanOrEqualTo(1);
        assertThat(count("event_relations")).isZero();
        assertThat(query("""
                SELECT count(*) FROM causal_open_model_reviews WHERE verdict->>'outcome' = 'LLM_UNRESOLVED'
                """)).isPositive();
        assertThat(query("""
                SELECT count(*) FROM causal_open_decisions WHERE publishable
                """)).isZero();
        assertThat(query("""
                SELECT count(*) FROM outbox_events WHERE event_type LIKE 'relation.%'
                """)).isZero();
        assertThat(causalEdges()).isZero();
        var callsBeforeReplay = chat.calls.get();
        replayCompletedReviews();
        assertThat(chat.calls.get()).isEqualTo(callsBeforeReplay);
        assertThat(count("event_relations")).isZero();
        assertThat(causalEdges()).isZero();
        assertThat(query("""
                SELECT count(*) FROM candidate_target_state
                WHERE dirty_revision > processed_revision
                """)).isZero();
        assertThat(query("""
                SELECT count(*) FROM causal_model_reviews
                WHERE outcome = 'TECHNICAL_BLOCKED'
                  AND (hard_block_codes IS NULL OR hard_block_codes = '[]'::jsonb
                       OR hard_block_codes::text LIKE '%ADJUDICATOR_CAUSALITYCONTRACTEXCEPTION%')
                """)).isZero();
        var technical = BenchmarkTechnicalCompletion.read(db);
        assertThat(technical)
                .containsEntry("currentFailedGroups", 0L)
                .containsEntry("schemaRepairExhausted", 0L)
                .containsEntry("latestUnresolvedTechnicalReviews", 0L);
        var technicalScore = new LinkedHashMap<String, Object>();
        technicalScore.put("gatePass", true);
        technicalScore.put("gateFailures", List.of());
        CausalBenchmarkV2Score.applyTechnicalCompletionGate(technicalScore, technical);
        assertThat(technicalScore.get("gatePass")).isEqualTo(true);
        assertThat(chat.calls.get()).isPositive();
        var selection = db.sql("""
                SELECT coalesce(string_agg(
                    origin || '#' || rank || '#' || selection_status || '#' || source_event_id::text, ','), '-')
                FROM candidate_selection_results
                """).query(String.class).single();
        var pending = db.sql("""
                SELECT coalesce(string_agg(status || ':' || coalesce(array_length(admissible_event_ids, 1), 0)::text, ','), '-')
                FROM candidate_proposition_pending
                """).query(String.class).single();
        var errors = db.sql("""
                SELECT coalesce(string_agg(coalesce(last_error_code, '-'), ','), '-')
                FROM candidate_target_state
                """).query(String.class).single();
        var duplicateSelections = query("""
                SELECT count(*) FROM (
                    SELECT run_id,source_event_id,count(*) AS rows
                    FROM candidate_selection_results
                    GROUP BY run_id,source_event_id HAVING count(*) > 1
                ) duplicate
                """);
        assertThat(duplicateSelections)
                .as(
                        "selection=%s pending=%s errors=%s stages=%s failure=%s",
                        selection, pending, errors, chat.stages(), chat.lastFailure())
                .isZero();
        assertThat(count("candidate_open_hypotheses")).isPositive();

        var target = db.sql("""
                SELECT target_event_id FROM candidate_search_runs
                ORDER BY target_generation DESC LIMIT 1
                """).query(UUID.class).single();
        var generation = db.sql("""
                SELECT max(target_generation) FROM candidate_search_runs WHERE target_event_id = :id
                """).param("id", target).query(Long.class).single();
        var runsBefore = query("SELECT count(*) FROM candidate_search_runs WHERE target_event_id = '" + target + "'");
        var groupId = UUID.randomUUID();
        assertThat(targetRefresh.request(target, generation, groupId, UUID.randomUUID()))
                .isEqualTo(CandidateTargetRefresh.Outcome.REQUESTED);
        var refreshDeadline = System.nanoTime() + WAIT.toNanos();
        while (System.nanoTime() < refreshDeadline
                && query("SELECT count(*) FROM candidate_search_runs WHERE target_event_id = '" + target + "'")
                        <= runsBefore) {
            Thread.sleep(500);
        }
        assertThat(query("SELECT count(*) FROM candidate_search_runs WHERE target_event_id = '" + target + "'"))
                .isGreaterThan(runsBefore);
        assertThat(targetRefresh.request(target, generation, groupId, UUID.randomUUID()))
                .isEqualTo(CandidateTargetRefresh.Outcome.DUPLICATE);
    }

    private long query(String sql) {
        return db.sql(sql).query(Long.class).single();
    }

    private void ingest(
            UUID sourceId,
            UUID runId,
            String suffix,
            String slug,
            String body,
            String type,
            String statement,
            String secondStatement) {
        var article = new NewsArticle(
                "provider-" + slug + "-" + suffix,
                URI.create("https://news.google.test/rss/" + slug + "/" + suffix),
                URI.create("https://publisher.test/articles/" + slug + "/" + suffix),
                slug,
                "Synthetic Publisher",
                Instant.parse("2026-11-13T08:00:00Z"),
                body,
                "en");
        chat.script(body, type, statement, secondStatement);
        ingestArticle.execute(sourceId, runId, UUID.randomUUID(), FetchedArticle.withoutPayload(article));
    }

    private void replayCompletedReviews() {
        var consumer = context.getBean(reviewConsumer());
        var payloads = db.sql("""
                SELECT payload::text FROM outbox_events
                WHERE event_type = 'causal-model-review.completed'
                """).query(String.class).list();
        payloads.forEach(payload -> ReflectionTestUtils.invokeMethod(consumer, "modelReviewCompletedV2", payload));
    }

    private long causalEdges() {
        try (var session = neo4j.session()) {
            return session.run("MATCH ()-[r:CAUSES|CONTRIBUTES_TO]->() RETURN count(r) AS n")
                    .single()
                    .get("n")
                    .asLong();
        }
    }

    private static Class<?> reviewConsumer() {
        try {
            return Class.forName("dev.vlfors.chainnews.validation.internal.adapter.messaging.ValidationConsumer");
        } catch (ClassNotFoundException missing) {
            throw new IllegalStateException(missing);
        }
    }

    private long count(String table) {
        return db.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single();
    }

    private String counts() {
        return "runs=" + count("event_extraction_runs")
                + " mentions=" + count("event_mentions")
                + " embeddings=" + count("event_mention_embeddings")
                + " decisions=" + count("event_resolution_decisions")
                + " candidates=" + count("causal_candidates")
                + " analyses=" + count("causal_analysis_results")
                + " reviews=" + count("causal_model_reviews")
                + " openHypotheses=" + count("candidate_open_hypotheses")
                + " openAssessments=" + count("causal_open_hypothesis_assessments")
                + " relations=" + count("event_relations");
    }

    @TestConfiguration
    static class SimulatedProviders {
        @Bean
        SimulatedChatModel simulatedChatModel() {
            return new SimulatedChatModel();
        }

        @Bean
        EmbeddingModel embeddingModel() {
            return new SimulatedEmbeddingModel();
        }
    }

    static final class SimulatedChatModel implements ChatModel {
        private final JsonMapper json = JsonMapper.builder().build();
        private final List<ArticleScript> articles = new CopyOnWriteArrayList<>();
        private final List<String> stages = new CopyOnWriteArrayList<>();
        private final AtomicInteger calls = new AtomicInteger();
        private volatile String lastFailure = "";

        void script(String body, String type, String statement, String secondStatement) {
            articles.add(new ArticleScript(body, type, statement, secondStatement));
        }

        String lastFailure() {
            return lastFailure;
        }

        List<String> stages() {
            return List.copyOf(stages);
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            var system = prompt.getInstructions().getFirst().getText();
            var user = prompt.getInstructions().getLast().getText();
            calls.incrementAndGet();
            stages.add(stage(system));
            try {
                var text = response(system, user);
                return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
            } catch (RuntimeException failure) {
                lastFailure = failure.getMessage();
                throw failure;
            }
        }

        @Override
        public ChatOptions getOptions() {
            return ChatOptions.builder().build();
        }

        private String response(String system, String user) {
            if (system.contains("Required-Role Repair")) return "{\"patches\":[]}";
            if (system.contains("You already received the event mentions")) {
                var article = articles.stream()
                        .filter(script -> user.contains(script.body()) && script.secondStatement() != null)
                        .findFirst();
                if (article.isEmpty()) return "{\"relationClaims\":[]}";
                return """
                        {"relationClaims":[{"causeKey":"M1","effectKey":"M2","authorPresentsAsExplanation":true,
                        "polarity":"SUPPORTS","attribution":"AUTHOR","hedged":false,"negated":false,
                        "evidence":[{"segmentId":"P001","quote":"%s"}]}]}
                        """.formatted(article.orElseThrow().body());
            }
            if (isExtractionPrompt(system)) {
                var article = articles.stream()
                        .filter(script -> user.contains(script.body()))
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("unscripted extraction article"));
                return extraction(article);
            }
            if (system.contains("Do not reconsider the decision.")) return adjudication(user);
            if (system.contains("final reviewer")) return unresolvedAdjudication(user);
            if (system.contains("Causal hypothesis assessment")) return analysis(user);
            throw new IllegalStateException(
                    "unscripted prompt: " + system.lines().findFirst().orElse(system));
        }

        private static String stage(String system) {
            if (system.contains("You already received the event mentions")) return "proposition";
            if (isExtractionPrompt(system)) return "extraction";
            if (system.contains("Do not reconsider the decision.")) return "review-repair";
            if (system.contains("final reviewer")) return "review";
            if (system.contains("Causal hypothesis assessment")) return "analysis";
            return "unknown";
        }

        private static boolean isExtractionPrompt(String system) {
            return system.contains("Event Extraction") || system.contains("Event Mention Extraction");
        }

        private String extraction(ArticleScript article) {
            var mentions = new ArrayList<Map<String, Object>>();
            mentions.add(mention("E1", article.type(), article.statement(), "Arab Light"));
            if (article.secondStatement() != null) {
                mentions.add(mention("E2", "MARKET_MOVEMENT", article.secondStatement(), "Brent"));
            }
            return json.writeValueAsString(Map.of("eventMentions", mentions, "relationClaims", List.of()));
        }

        private static Map<String, Object> mention(String key, String type, String statement, String asset) {
            var time = new LinkedHashMap<String, Object>();
            time.put("expression", null);
            time.put("start", null);
            time.put("end", null);
            time.put("kind", "UNKNOWN");
            time.put("granularity", "UNKNOWN");
            time.put("segmentId", null);
            var mention = new LinkedHashMap<String, Object>();
            mention.put("key", key);
            mention.put("type", type);
            mention.put("statement", statement);
            mention.put("modality", "OCCURRED");
            mention.put("arguments", List.of(Map.of("role", "ASSET", "value", asset, "segmentId", "P001")));
            mention.put("time", time);
            mention.put("evidence", List.of(Map.of("segmentId", "P001")));
            return mention;
        }

        private String analysis(String user) {
            var payload = json.readTree(user.substring(user.indexOf("{"), user.lastIndexOf("}") + 1));
            var groups = new ArrayList<String>();
            for (var group : payload.path("groups")) {
                var pairs = new ArrayList<String>();
                for (var pair : group.path("pairs")) {
                    pairs.add("""
                            {"candidateRef":"%s","recommendedRelationType":null,"assessmentConclusion":"NOT_SUPPORTED",
                            "reasonCodes":["INSUFFICIENT_EVIDENCE"],"confidence":0.2,"mechanismChain":[],"evidenceLinks":[],
                            "alternativeCauses":[],"assumptions":[],"uncertaintyCodes":["NO_COUNTER_EVIDENCE_PROVIDED"],
                            "uncertainties":["simulated"],"rationale":"Simulated insufficient evidence."}
                            """.formatted(pair.path("ref").asString()));
                }
                groups.add("""
                        {"groupRef":"%s","pairs":[%s],"comparativeOrder":[],"competingCauses":[],
                        "jointInfluenceSets":[],"uncertainties":[]}
                        """.formatted(group.path("ref").asString(), String.join(",", pairs)));
            }
            return "{\"groups\":[" + String.join(",", groups) + "],\"crossGroupObservations\":[]}";
        }

        private String adjudication(String user) {
            var evidence = firstEvidenceId(json.readTree(user));
            if (evidence == null) {
                throw new IllegalStateException(
                        "review prompt has no evidenceId: " + user.substring(0, Math.min(user.length(), 400)));
            }
            return """
                    {"outcome":"LLM_ACCEPT","relationType":"CONTRIBUTES_TO","evidenceLevel":"REPORTED",
                    "direction":"FORWARD","directionEvidenceIds":[],"caseEvidenceIds":["%s"],
                    "counterEvidenceIds":[],"mechanismSteps":[{"description":"presented link","supportBasis":"CASE_EVIDENCE","evidenceIds":["%s"]}],
                    "alternatives":[],"temporalAssessment":"UNRESOLVED","temporalEvidenceIds":[],
                    "confidence":0.6,"reasonCodes":["REPORTED"],
                    "rationale":"Repaired accept keeps the same verdict."}
                    """.formatted(evidence, evidence);
        }

        private String unresolvedAdjudication(String user) {
            var evidence = firstEvidenceId(json.readTree(user));
            if (evidence == null) {
                throw new IllegalStateException(
                        "review prompt has no evidenceId: " + user.substring(0, Math.min(user.length(), 400)));
            }
            return """
                    {"outcome":"LLM_UNRESOLVED","relationType":null,"evidenceLevel":"HYPOTHESIZED",
                    "direction":"UNRESOLVED","directionEvidenceIds":["%s"],"caseEvidenceIds":["%s"],
                    "counterEvidenceIds":[],"mechanismSteps":[],"alternatives":[],
                    "temporalAssessment":"UNRESOLVED","temporalEvidenceIds":[],
                    "confidence":0.2,"reasonCodes":["INSUFFICIENT_EVIDENCE"],
                    "rationale":"Scripted open review keeps unsupported evidence inactive."}
                    """.formatted(evidence, evidence);
        }

        private static String firstEvidenceId(JsonNode node) {
            var dossier = node.path("dossierEvidenceIds");
            if (dossier.isArray() && !dossier.isEmpty() && dossier.get(0).isTextual())
                return dossier.get(0).asString();
            if (node.isObject() && node.hasNonNull("evidenceId"))
                return node.get("evidenceId").asString();
            for (var child : node) {
                var found = firstEvidenceId(child);
                if (found != null) return found;
            }
            return null;
        }
    }

    static final class SimulatedEmbeddingModel implements EmbeddingModel {
        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            var results = new ArrayList<Embedding>();
            for (var index = 0; index < request.getInstructions().size(); index++) {
                results.add(new Embedding(new float[] {0.2f, 0.2f, 0.2f, 0.2f, 0.2f, 0.2f, 0.2f, 0.2f}, index));
            }
            return new EmbeddingResponse(results);
        }

        @Override
        public float[] embed(Document document) {
            return new float[] {0.2f, 0.2f, 0.2f, 0.2f, 0.2f, 0.2f, 0.2f, 0.2f};
        }

        @Override
        public int dimensions() {
            return 8;
        }
    }

    private record ArticleScript(
            String body, String type, String statement, String secondStatement) {}
}
