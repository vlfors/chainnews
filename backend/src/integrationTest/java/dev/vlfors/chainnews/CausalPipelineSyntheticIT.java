package dev.vlfors.chainnews;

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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Full pipeline with scripted providers. This checks that an article can travel through extraction,
 * embeddings, resolution, search, analysis, policy, review and validation without OpenRouter.
 * The scripted answers are a flow fixture, not evidence of model understanding.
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
            "chainnews.candidates.impact-exposure-enabled=true",
            "chainnews.candidates.impact-exposure-quota=5",
            "chainnews.candidates.worker-delay=PT1S",
            "chainnews.causality.worker-delay=PT1S",
            "chainnews.causality.group-quiet-period=PT5S",
            "chainnews.causality.group-max-wait=PT30S",
            "chainnews.causality.review-retry-base-delay=PT1S",
            "chainnews.causality.review-retry-max-delay=PT2S"
        })
@Import({TestcontainersConfiguration.class, CausalPipelineSyntheticIT.SimulatedProviders.class})
@ActiveProfiles("test")
class CausalPipelineSyntheticIT {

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

    @Test
    void twoArticlesReachReviewWithoutAnExternalProvider() {
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        var sourceId = sources.registerAndRequireEnabled(
                new NewsSourceDefinition("synthetic-flow-" + suffix, "Synthetic flow", NewsSourceType.GOOGLE_NEWS_RSS));
        var runId = runs.start(sourceId, NewsQuery.us("synthetic " + suffix), UUID.randomUUID());
        ingest(
                sourceId,
                runId,
                suffix,
                "fund-outflow",
                "Brent funds recorded net outflows and Brent moved the same day.",
                "FUND_REDEMPTION_PRESSURE",
                "Brent funds recorded net outflows.",
                true);
        ingest(
                sourceId,
                runId,
                suffix,
                "brent-move",
                "Brent moved after the fund outflows.",
                "MARKET_MOVEMENT",
                "Brent moved after the fund outflows.",
                false);
        var b09Body = "Ethereum traded at $2,027 on Tuesday, November 10, 2026, down 20% over the last "
                + "30 days, and Solana fell 26% over the last 30 days to $82. Analysts said ETF outflows "
                + "were driving the selling.";
        var b09 = ingestSpeechAct(sourceId, runId, suffix, "b09", b09Body, true);
        var positiveSpeechAct = ingestSpeechAct(
                sourceId,
                runId,
                suffix,
                "warning",
                "The company's emergency warning triggered an immediate sell-off.",
                false);
        runs.complete(runId, 4, 4, 0, 0);

        await("all scripted articles reach their expected pipeline states")
                .atMost(WAIT)
                .pollInterval(Duration.ofMillis(500))
                .untilAsserted(() -> assertPipelineCompleted(b09, positiveSpeechAct));
    }

    private void assertPipelineCompleted(UUID attributedArticle, UUID warningArticle) {
        assertThat(chat.stages())
                .as(
                        "scripted stages %s counts %s reviewOutcomes=%s last=%s",
                        chat.stages(), counts(), reviewOutcomes(), chat.lastFailure())
                .contains("extraction", "proposition", "analysis", "review");
        assertThat(count("event_extraction_runs")).isEqualTo(4);
        assertThat(count("event_mentions")).isEqualTo(9);
        assertThat(count("event_mention_embeddings")).isEqualTo(9);
        assertThat(count("event_resolution_decisions")).isGreaterThanOrEqualTo(9);
        assertThat(db.sql("""
                        SELECT count(*) FROM events
                        WHERE canonical_type IS NULL
                          AND raw_type_label = 'FUND_REDEMPTION_PRESSURE'
                          AND classification_state = 'UNCLASSIFIED'
                """).query(Long.class).single()).isEqualTo(1L);
        assertThat(db.sql("""
                        SELECT count(*) FROM candidate_event_facts
                        WHERE canonical_type IS NULL
                          AND raw_type_label = 'FUND_REDEMPTION_PRESSURE'
                          AND classification_state = 'UNCLASSIFIED'
                """).query(Long.class).single()).isEqualTo(1L);
        assertThat(count("causal_candidates")).isGreaterThanOrEqualTo(1);
        assertThat(count("causal_analysis_results")).isGreaterThanOrEqualTo(1);
        assertThat(count("causal_model_reviews"))
                .as(
                        "candidate review requests=%s, open reviews=%s, last scripted failure=%s",
                        count("causal_model_review_requests"), count("causal_open_model_reviews"), chat.lastFailure())
                .isGreaterThanOrEqualTo(1);
        assertThat(completedCurrentTerraReviews()).isGreaterThanOrEqualTo(1);
        assertThat(deferredUnknownTypeDecisions())
                .as("counts=%s reviewOutcomes=%s last=%s", counts(), reviewOutcomes(), chat.lastFailure())
                .isGreaterThanOrEqualTo(1L);
        assertThat(db.sql("""
                        SELECT count(*)
                        FROM relation_publication_state_current publication
                        JOIN causal_decisions decision ON decision.decision_id = publication.decision_id
                        WHERE decision.authority = 'LLM'
                          AND decision.outcome = 'ACCEPT'
                          AND publication.state = 'SHADOW'
                """).query(Long.class).single()).isGreaterThanOrEqualTo(1L);
        assertThat(count("event_relations")).isZero();
        assertThat(claimsForArticle(attributedArticle)).containsExactly("ETF outflows->selling:ATTRIBUTED:Analysts");
        assertThat(forbiddenSpeechActClaims(attributedArticle, "Analysts said")).isZero();
        assertThat(assessmentForPair(attributedArticle, "ETF outflows", "selling"))
                .as("endpoint-path state: %s", openPathState())
                .isEqualTo(1L);
        assertThat(claimsForArticle(warningArticle)).containsExactly("emergency warning->sell-off:AUTHOR:-");
        assertThat(assessmentForPair(warningArticle, "emergency warning", "sell-off"))
                .as("endpoint-path state: %s", openPathState())
                .isEqualTo(1L);
    }

    private UUID ingest(
            UUID sourceId,
            UUID runId,
            String suffix,
            String slug,
            String body,
            String type,
            String statement,
            boolean secondMention) {
        chat.script(body, type, statement, secondMention);
        return ingest(sourceId, runId, suffix, slug, body);
    }

    private UUID ingestSpeechAct(
            UUID sourceId, UUID runId, String suffix, String slug, String body, boolean attributedContent) {
        chat.scriptSpeechAct(body, attributedContent);
        return ingest(sourceId, runId, suffix, slug, body);
    }

    private UUID ingest(UUID sourceId, UUID runId, String suffix, String slug, String body) {
        var canonical = URI.create("https://publisher.test/articles/" + slug + "/" + suffix);
        var article = new NewsArticle(
                "provider-" + slug + "-" + suffix,
                URI.create("https://news.google.test/rss/" + slug + "/" + suffix),
                canonical,
                slug,
                "Synthetic Publisher",
                Instant.parse("2026-11-13T08:00:00Z"),
                body,
                "en");
        ingestArticle.execute(sourceId, runId, UUID.randomUUID(), FetchedArticle.withoutPayload(article));
        return db.sql("SELECT id FROM articles WHERE canonical_url=:url")
                .param("url", canonical.toString())
                .query(UUID.class)
                .single();
    }

    private long assessmentForPair(UUID articleId, String cause, String effect) {
        return db.sql("""
                SELECT count(*) FROM (
                    SELECT assessment.analysis_id
                    FROM causal_open_hypothesis_assessments assessment
                    JOIN causal_open_hypothesis_claims lineage
                      ON lineage.hypothesis_id=assessment.hypothesis_id
                    JOIN event_relation_claims claim ON claim.id=lineage.claim_id
                    JOIN event_mentions source ON source.id=claim.cause_mention_id
                    JOIN event_mentions target ON target.id=claim.effect_mention_id
                    JOIN event_extraction_runs run ON run.id=claim.extraction_run_id
                    WHERE run.article_id=:article AND source.statement=:cause AND target.statement=:effect
                    UNION
                    SELECT analysis.analysis_id
                    FROM event_relation_claims claim
                    JOIN event_mentions source ON source.id=claim.cause_mention_id
                    JOIN event_mentions target ON target.id=claim.effect_mention_id
                    JOIN event_extraction_runs run ON run.id=claim.extraction_run_id
                    JOIN event_mention_assignments source_assignment
                      ON source_assignment.mention_id=source.id AND source_assignment.active
                    JOIN event_mention_assignments target_assignment
                      ON target_assignment.mention_id=target.id AND target_assignment.active
                    JOIN causal_analysis_results analysis
                      ON analysis.source_event_id=source_assignment.event_id
                     AND analysis.target_event_id=target_assignment.event_id
                    WHERE run.article_id=:article AND source.statement=:cause AND target.statement=:effect
                ) assessed
                """)
                .param("article", articleId)
                .param("cause", cause)
                .param("effect", effect)
                .query(Long.class)
                .single();
    }

    private List<String> claimsForArticle(UUID articleId) {
        return db.sql("""
                SELECT source.statement || '->' || target.statement || ':' || claim.attribution || ':'
                       || COALESCE(claim.attributed_to, '-')
                FROM event_relation_claims claim
                JOIN event_mentions source ON source.id=claim.cause_mention_id
                JOIN event_mentions target ON target.id=claim.effect_mention_id
                JOIN event_extraction_runs run ON run.id=claim.extraction_run_id
                WHERE run.article_id=:article ORDER BY claim.claim_index
                """).param("article", articleId).query(String.class).list();
    }

    private long forbiddenSpeechActClaims(UUID articleId, String speechAct) {
        return db.sql("""
                SELECT count(*) FROM event_relation_claims claim
                JOIN event_mentions source ON source.id=claim.cause_mention_id
                JOIN event_extraction_runs run ON run.id=claim.extraction_run_id
                WHERE run.article_id=:article AND source.statement=:speech
                """)
                .param("article", articleId)
                .param("speech", speechAct)
                .query(Long.class)
                .single();
    }

    private String openPathState() {
        return db.sql("""
                SELECT COALESCE(string_agg(state, ',' ORDER BY state), '-') FROM (
                    SELECT 'intake:' || processing_state || ':' || count(*) AS state
                    FROM causal_open_candidate_intake GROUP BY processing_state
                    UNION ALL
                    SELECT 'work:' || status || ':' || COALESCE(completion_code, last_error_code, '-')
                           || ':' || count(*) AS state
                    FROM causal_open_hypothesis_work GROUP BY status, completion_code, last_error_code
                    UNION ALL
                    SELECT 'assessment:' || count(*) AS state FROM causal_open_hypothesis_assessments
                ) states
                """).query(String.class).single();
    }

    private long count(String table) {
        return db.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single();
    }

    private long deferredUnknownTypeDecisions() {
        return db.sql("""
                        SELECT count(*)
                        FROM causal_decisions decision
                        JOIN causal_analysis_results analysis ON analysis.analysis_id = decision.analysis_id
                        JOIN causal_candidates candidate ON candidate.candidate_id = decision.candidate_id
                        JOIN candidate_event_facts source ON source.event_id = candidate.source_event_id
                        JOIN candidate_event_facts target ON target.event_id = candidate.target_event_id
                        WHERE decision.authority = 'POLICY'
                          AND decision.outcome = 'DEFER'
                          AND analysis.quality_status = 'DETERMINISTIC'
                          AND (source.canonical_type IS NULL OR target.canonical_type IS NULL)
                """).query(Long.class).single();
    }

    private long completedCurrentTerraReviews() {
        return db.sql("""
                SELECT COUNT(*)
                FROM causal_model_reviews review
                JOIN causal_model_review_requests request
                  ON request.request_id = review.causation_id
                 AND request.hypothesis_id = review.hypothesis_id
                 AND request.analysis_id = review.analysis_id
                 AND request.candidate_id = review.candidate_id
                 AND request.input_fingerprint = review.input_fingerprint
                 AND request.next_tier = review.model_tier
                JOIN causal_model_review_calls call
                  ON call.request_id = request.request_id
                 AND call.hypothesis_id = review.hypothesis_id
                 AND call.input_fingerprint = review.input_fingerprint
                 AND call.model_tier = review.model_tier
                 AND call.prompt_version = review.prompt_version
                 AND call.model = review.model
                JOIN causal_analysis_results analysis
                  ON analysis.analysis_id = review.analysis_id
                 AND analysis.candidate_id = review.candidate_id
                JOIN causal_target_groups target_group
                  ON target_group.group_id = analysis.group_id
                JOIN causal_target_state target_state
                  ON target_state.target_event_id = target_group.target_event_id
                 AND target_state.current_group_id = target_group.group_id
                 AND target_state.current_generation = target_group.target_generation
                WHERE review.outcome <> 'TECHNICAL_BLOCKED'
                  AND review.model_tier = 'TERRA'
                  AND review.model = 'simulated-terra'
                  AND call.status = 'COMPLETED'
                """).query(Long.class).single();
    }

    private String reviewOutcomes() {
        return db.sql("""
                SELECT COALESCE(string_agg(
                    outcome || ':' || COALESCE(hard_block_codes::text, '[]') || ':' || amount,
                    ',' ORDER BY outcome, hard_block_codes::text), '-')
                FROM (
                    SELECT outcome, hard_block_codes, COUNT(*)::text AS amount
                    FROM causal_model_reviews
                    GROUP BY outcome, hard_block_codes
                ) grouped
                """).query(String.class).single();
    }

    private String counts() {
        return "runs=" + count("event_extraction_runs")
                + " mentions=" + count("event_mentions")
                + " embeddings=" + count("event_mention_embeddings")
                + " decisions=" + count("event_resolution_decisions")
                + " candidates=" + count("causal_candidates")
                + " analyses=" + count("causal_analysis_results")
                + " reviews=" + count("causal_model_reviews")
                + " currentTerraReviews=" + completedCurrentTerraReviews()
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
        private volatile String lastFailure = "";

        void script(String body, String type, String statement, boolean secondMention) {
            var mentions = new ArrayList<MentionScript>();
            mentions.add(new MentionScript(type, statement, "ASSET", "Brent", "P001"));
            if (secondMention) {
                mentions.add(new MentionScript("MARKET_MOVEMENT", "Brent rose the same day", "ASSET", "Brent", "P001"));
            }
            articles.add(new ArticleScript(body, List.copyOf(mentions), null));
        }

        void scriptSpeechAct(String body, boolean attributedContent) {
            if (attributedContent) {
                articles.add(new ArticleScript(
                        body,
                        List.of(
                                new MentionScript("MARKET_MOVEMENT", "Ethereum traded", "ASSET", "Ethereum", "P001"),
                                new MentionScript("ANALYST_STATEMENT", "Analysts said", "SUBJECT", "Analysts", "P002"),
                                new MentionScript("ETF_OUTFLOW", "ETF outflows", "SUBJECT", "ETF", "P002"),
                                new MentionScript("SELLING", "selling", "SUBJECT", "selling", "P002")),
                        new PropositionScript(
                                3, 4, "ATTRIBUTED", "Analysts", "ETF outflows were driving the selling", "P002")));
            } else {
                articles.add(new ArticleScript(
                        body,
                        List.of(
                                new MentionScript("ANNOUNCEMENT", "emergency warning", "SUBJECT", "company", "P001"),
                                new MentionScript("SELLING", "sell-off", "SUBJECT", "sell-off", "P001")),
                        new PropositionScript(
                                1, 2, "AUTHOR", null, "emergency warning triggered an immediate sell-off", "P001")));
            }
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
            if (system.contains("Required-Role Repair")) {
                return "{\"patches\":[]}";
            }
            if (system.contains("You already received the event mentions")) {
                var article = articles.stream()
                        .filter(script -> matches(script, user))
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("unscripted proposition article"));
                return proposition(article);
            }
            if (isExtractionPrompt(system)) {
                var article = articles.stream()
                        .filter(script -> matches(script, user))
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("unscripted extraction article"));
                return extraction(article);
            }
            if (system.contains("final reviewer")) return adjudication(user);
            if (system.contains("Causal hypothesis assessment")) return analysis(user);
            throw new IllegalStateException(
                    "unscripted prompt: " + system.lines().findFirst().orElse(system));
        }

        private static boolean matches(ArticleScript script, String user) {
            return user.contains(script.body())
                    || script.mentions().stream().anyMatch(mention -> user.contains(mention.statement()));
        }

        private static String stage(String system) {
            if (system.contains("You already received the event mentions")) return "proposition";
            if (isExtractionPrompt(system)) return "extraction";
            if (system.contains("final reviewer")) return "review";
            if (system.contains("Causal hypothesis assessment")) return "analysis";
            return "unknown";
        }

        private static boolean isExtractionPrompt(String system) {
            return system.contains("Event Extraction") || system.contains("Event Mention Extraction");
        }

        private String extraction(ArticleScript article) {
            var mentions = new ArrayList<Map<String, Object>>();
            for (var index = 0; index < article.mentions().size(); index++) {
                var mention = article.mentions().get(index);
                mentions.add(mention(
                        "E" + (index + 1),
                        mention.type(),
                        mention.statement(),
                        mention.role(),
                        mention.argument(),
                        mention.segmentId()));
            }
            return json.writeValueAsString(Map.of("eventMentions", mentions, "relationClaims", List.of()));
        }

        private String proposition(ArticleScript article) {
            if (article.proposition() == null) return "{\"relationClaims\":[]}";
            var claim = new LinkedHashMap<String, Object>();
            claim.put("causeKey", "M" + article.proposition().causeIndex());
            claim.put("effectKey", "M" + article.proposition().effectIndex());
            claim.put("kind", null);
            claim.put("authorPresentsAsExplanation", true);
            claim.put("polarity", "SUPPORTS");
            claim.put("attribution", article.proposition().attribution());
            if (article.proposition().attributedTo() != null) {
                claim.put("attributedTo", article.proposition().attributedTo());
            }
            claim.put("hedged", false);
            claim.put("negated", false);
            claim.put(
                    "evidence",
                    List.of(Map.of(
                            "segmentId",
                            article.proposition().segmentId(),
                            "quote",
                            article.proposition().quote())));
            return json.writeValueAsString(Map.of("relationClaims", List.of(claim)));
        }

        private static Map<String, Object> mention(
                String key, String type, String statement, String role, String argument, String segmentId) {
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
            mention.put("arguments", List.of(Map.of("role", role, "value", argument, "segmentId", segmentId)));
            mention.put("time", time);
            mention.put("evidence", List.of(Map.of("segmentId", segmentId)));
            return mention;
        }

        private String analysis(String user) {
            var payload = json.readTree(user.substring(user.indexOf("{"), user.lastIndexOf("}") + 1));
            var groups = new ArrayList<String>();
            for (var group : payload.path("groups")) {
                var pairs = new ArrayList<String>();
                for (var pair : group.path("pairs")) {
                    pairs.add("""
                            {"candidateRef":"%s","recommendedRelationType":null,"assessmentConclusion":"UNDETERMINED",
                            "reasonCodes":["INSUFFICIENT_EVIDENCE"],"confidence":0.6,"mechanismChain":[],"evidenceLinks":[],
                            "alternativeCauses":[],"assumptions":[],"uncertaintyCodes":["NO_COUNTER_EVIDENCE_PROVIDED"],
                            "uncertainties":["simulated"],"rationale":"Simulated strong uncertainty requires review."}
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
                    {"outcome":"LLM_ACCEPT","relationType":"CONTRIBUTES_TO","evidenceLevel":"SUPPORTED",
                    "direction":"FORWARD","directionEvidenceIds":["%s"],"caseEvidenceIds":["%s"],
                    "counterEvidenceIds":[],"mechanismSteps":[{"description":"Fixture evidence supports the pair.",
                    "supportBasis":"CASE_EVIDENCE","evidenceIds":["%s"]}],"alternatives":[],
                    "temporalAssessment":"COMPATIBLE","temporalEvidenceIds":["%s"],
                    "confidence":0.9,"reasonCodes":["SCRIPTED_UNKNOWN_TYPE_ACCEPT"],
                    "rationale":"The evidence supports the directed relation independently of classification."}
                    """.formatted(evidence, evidence, evidence, evidence);
        }

        private static String firstEvidenceId(JsonNode node) {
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
                results.add(new Embedding(vector(request.getInstructions().get(index)), index));
            }
            return new EmbeddingResponse(results);
        }

        @Override
        public float[] embed(Document document) {
            return vector(document.getText());
        }

        @Override
        public int dimensions() {
            return 8;
        }

        private static float[] vector(String text) {
            var normalized = text.toLowerCase(Locale.ROOT);
            if (normalized.contains("brent")) return basis(0);
            if (normalized.contains("ethereum")) return basis(1);
            if (normalized.contains("analyst")) return basis(2);
            if (normalized.contains("etf outflow")) return basis(3);
            if (normalized.contains("selling")) return basis(4);
            if (normalized.contains("emergency warning")) return basis(5);
            if (normalized.contains("sell-off")) return basis(6);
            return basis(7);
        }

        private static float[] basis(int index) {
            var vector = new float[8];
            vector[index] = 1.0f;
            return vector;
        }
    }

    private record ArticleScript(String body, List<MentionScript> mentions, PropositionScript proposition) {}

    private record MentionScript(String type, String statement, String role, String argument, String segmentId) {}

    private record PropositionScript(
            int causeIndex, int effectIndex, String attribution, String attributedTo, String quote, String segmentId) {}
}
