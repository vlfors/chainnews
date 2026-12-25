package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.application.extraction.ArticleForExtraction;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegmenter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Stage-6 slice experiment (RC-02 + RC-03): runs the production extraction prompt and the
 * experimental relation-claims addendum on the control-set articles with the same model, and
 * writes raw responses for offline evaluation. Reads PostgreSQL, writes nothing to it.
 */
@EnabledIfEnvironmentVariable(named = "CHAINNEWS_RUN_RELATION_CLAIMS_EXPERIMENT", matches = "(?i)true")
class RelationClaimsExtractionExperimentIT {

    private static final String ADDENDUM = "experiments/relation-claims/v4-addendum.md";
    private static final int PARALLELISM = 4;

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void extractsControlSetWithBaselineAndExperimentalPrompt() throws Exception {
        var goldSet = Path.of(required("CHAINNEWS_GOLD_SET"));
        var out = Path.of(required("CHAINNEWS_EXPERIMENT_OUT"));
        Files.createDirectories(out);

        var model = env("CHAINNEWS_EVENT_EXTRACTION_MODEL", "openai/gpt-5.6-luna");
        var chatModel = new OpenRouterChatModelConfiguration()
                .openRouterChatModel(
                        new EventExtractionProperties(true, model, Duration.ofSeconds(180), 1),
                        new OpenRouterProperties(
                                env("CHAINNEWS_OPENROUTER_BASE_URL", OpenRouterProperties.DEFAULT_BASE_URL),
                                required("CHAINNEWS_OPENROUTER_API_KEY")));
        var db = JdbcClient.create(new DriverManagerDataSource(
                env("CHAINNEWS_POSTGRES_URL", "jdbc:postgresql://127.0.0.1:5432/chainnews"),
                env("CHAINNEWS_POSTGRES_USER", "postgres"),
                env("CHAINNEWS_POSTGRES_PASSWORD", "postgres")));

        var promptFactory = new EventExtractionPromptFactory(json);
        var segmenter = new ArticleSegmenter();
        var addendum = resource(env("CHAINNEWS_EXPERIMENT_ADDENDUM", ADDENDUM));
        // "none" skips a side, so repeated runs of one variant need no other calls.
        var baselineVariant = env("CHAINNEWS_EXPERIMENT_BASELINE_VARIANT", "baseline-v3");
        var variant = env("CHAINNEWS_EXPERIMENT_VARIANT", "experimental-v4");
        var parallelism = Integer.parseInt(env("CHAINNEWS_EXPERIMENT_PARALLELISM", String.valueOf(PARALLELISM)));
        var articleIds = articleIds(goldSet);

        var executor = Executors.newFixedThreadPool(parallelism);
        var futures = new ArrayList<Future<?>>();
        for (var articleId : articleIds) {
            futures.add(executor.submit(() -> {
                var article = load(db, articleId);
                var segments = segmenter.segment(article);
                var prompt = promptFactory.create(article, segments);
                if (!"none".equals(baselineVariant)) {
                    run(
                            chatModel,
                            out,
                            articleId,
                            baselineVariant,
                            prompt.systemInstruction(),
                            prompt.userMessage(),
                            model);
                }
                if (!"none".equals(variant)) {
                    run(
                            chatModel,
                            out,
                            articleId,
                            variant,
                            prompt.systemInstruction() + "\n\n" + addendum,
                            prompt.userMessage(),
                            model);
                }
                return null;
            }));
        }
        for (var future : futures) {
            future.get();
        }
        executor.shutdown();

        for (var produced : List.of(baselineVariant, variant)) {
            if ("none".equals(produced)) {
                continue;
            }
            try (var files = Files.list(out)) {
                assertThat(files.filter(file -> file.toString().endsWith("." + produced + ".json"))
                                .count())
                        .isEqualTo(articleIds.size());
            }
        }
    }

    private void run(
            ChatModel chatModel, Path out, UUID articleId, String variant, String system, String user, String model)
            throws IOException {
        var target = out.resolve(articleId + "." + variant + ".json");
        if (Files.exists(target) && !json.readTree(target.toFile()).has("error")) {
            return; // keep a successful response; rerun only failed or missing calls
        }
        var record = json.createObjectNode();
        record.put("articleId", articleId.toString());
        record.put("variant", variant);
        record.put("model", model);
        record.put("startedAt", Instant.now().toString());
        var started = System.nanoTime();
        try {
            var response = chatModel.call(new Prompt(List.of(new SystemMessage(system), new UserMessage(user))));
            record.put("response", response.getResult().getOutput().getText());
            var usage = response.getMetadata().getUsage();
            if (usage != null) {
                record.put("promptTokens", usage.getPromptTokens());
                record.put("completionTokens", usage.getCompletionTokens());
            }
        } catch (RuntimeException failure) {
            record.put("error", failure.getClass().getName() + ": " + failure.getMessage());
        }
        record.put("latencyMs", Duration.ofNanos(System.nanoTime() - started).toMillis());
        record.put("userMessage", user);
        Files.writeString(
                out.resolve(articleId + "." + variant + ".json"),
                json.writeValueAsString(record),
                StandardCharsets.UTF_8);
    }

    private List<UUID> articleIds(Path goldSet) throws IOException {
        var root = json.readTree(goldSet.toFile());
        var ids = new ArrayList<UUID>();
        for (var item : root.get("items")) {
            if ("DONE".equals(item.get("labels").get("review_status").asString())) {
                var id = UUID.fromString(item.get("article").get("id").asString());
                if (!ids.contains(id)) {
                    ids.add(id);
                }
            }
        }
        return ids;
    }

    private ArticleForExtraction load(JdbcClient db, UUID articleId) {
        return db.sql("SELECT id, title, published_at, language, content FROM articles WHERE id = :id")
                .param("id", articleId)
                .query((row, n) -> new ArticleForExtraction(
                        row.getObject("id", UUID.class),
                        row.getString("title"),
                        row.getObject("published_at", OffsetDateTime.class).toInstant(),
                        row.getString("language"),
                        row.getString("content")))
                .single();
    }

    private static String resource(String name) throws IOException {
        try (var input =
                RelationClaimsExtractionExperimentIT.class.getClassLoader().getResourceAsStream(name)) {
            if (input == null) {
                throw new IllegalStateException("Missing resource " + name);
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String required(String name) {
        var value = System.getenv(name);
        assertThat(value).as(name + " must be set").isNotBlank();
        return value;
    }

    private static String env(String name, String fallback) {
        var value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
