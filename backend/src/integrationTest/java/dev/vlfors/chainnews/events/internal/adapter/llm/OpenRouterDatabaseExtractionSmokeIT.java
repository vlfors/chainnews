package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.adapter.persistence.JdbcExtractionResultStore;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleForExtraction;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegmenter;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraftConverter;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionValidator;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractArticleEvents;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractionResult;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Diagnostic smoke test over real articles already stored in the local
 * ChainNews database. Persistence is opt-in; generated artifacts always go to
 * the Gradle build tree.
 */
@EnabledIfEnvironmentVariable(named = "CHAINNEWS_RUN_OPENROUTER_DB_SMOKE", matches = "(?i)true")
class OpenRouterDatabaseExtractionSmokeIT {

    private static final int MAX_ARTICLES = 5;
    private static final String DEFAULT_MODEL = "openai/gpt-5.6-luna";
    private static final String DEFAULT_ARTICLE_IDS = String.join(
            ",",
            "7add8649-d0e4-4226-9557-9250fb3ccd78",
            "ca2eeccf-adb9-4019-8ad8-6de73c6efe28",
            "0112b736-fbca-4c9a-a460-e556e598f45b");
    private static final Path DEFAULT_OUTPUT_DIRECTORY = Path.of("build", "reports", "day-15-openrouter");

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void extractsStoredArticlesAndWritesDiagnosticArtifacts() throws IOException, SQLException {
        var outputDirectory = outputDirectory();
        Files.createDirectories(outputDirectory);
        var persistence = persistence();

        var model = environment("CHAINNEWS_EVENT_EXTRACTION_MODEL", DEFAULT_MODEL);
        var extraction = new EventExtractionProperties(true, model, Duration.ofSeconds(90), 1);
        var openRouter = new OpenRouterProperties(
                environment("CHAINNEWS_OPENROUTER_BASE_URL", OpenRouterProperties.DEFAULT_BASE_URL),
                requiredEnvironment("CHAINNEWS_OPENROUTER_API_KEY"));
        var recordingModel = new RecordingChatModel(
                new OpenRouterChatModelConfiguration().openRouterChatModel(extraction, openRouter));
        var promptFactory = new EventExtractionPromptFactory(objectMapper);
        var extractor = new SpringAiEventExtractor(
                recordingModel,
                promptFactory,
                new EventExtractionResponseDecoder(new EventExtractionJsonSchemaValidator(objectMapper), objectMapper),
                new RequiredRoleRepairPromptFactory(objectMapper, promptFactory),
                new RequiredRoleRepairResponseDecoder(objectMapper),
                model);
        var segmenter = new ArticleSegmenter();
        var flow = new ExtractArticleEvents(
                segmenter, extractor, new EventMentionDraftConverter(new EventMentionValidator()));

        var articles = loadArticles(articleIds());
        var manifest = objectMapper.createObjectNode();
        manifest.put("generatedAt", Instant.now().toString());
        manifest.put("model", model);
        manifest.put("persistenceEnabled", persistence != null);
        var manifestArticles = manifest.putArray("articles");
        var failures = new ArrayList<String>();

        for (var article : articles) {
            recordingModel.reset();
            var segments = segmenter.segment(article.extractionArticle());
            var prompt = promptFactory.create(article.extractionArticle(), segments);
            var artifact = artifactBase(article, segments, prompt, model);
            var manifestArticle = manifestArticles.addObject();
            manifestArticle.put("articleId", article.id().toString());
            manifestArticle.put("title", article.title());

            try {
                var result = flow.execute(article.extractionArticle());
                artifact.put("status", "VERIFIED");
                artifact.set("verifiedResult", objectMapper.valueToTree(result));
                manifestArticle.put("status", "VERIFIED");
                manifestArticle.put("mentionCount", result.mentions().size());
                if (persistence != null) {
                    var stored = persistence.save(result);
                    var database = artifact.putObject("database");
                    database.put("extractionRunId", stored.runId().toString());
                    database.put("writeOutcome", stored.outcome());
                    manifestArticle.put(
                            "databaseExtractionRunId", stored.runId().toString());
                    manifestArticle.put("databaseWriteOutcome", stored.outcome());
                }
            } catch (RuntimeException exception) {
                artifact.put("status", "REJECTED");
                writeError(artifact, exception);
                manifestArticle.put("status", "REJECTED");
                manifestArticle.put("errorType", exception.getClass().getSimpleName());
                failures.add(
                        article.id() + ": " + exception.getClass().getSimpleName() + " - " + exception.getMessage());
            }

            writeRawModelResponse(artifact, recordingModel.rawResponse());
            var artifactPath = outputDirectory.resolve(article.id() + ".json");
            writeJson(artifactPath, artifact);
            manifestArticle.put(
                    "artifact", outputDirectory.relativize(artifactPath).toString());
        }

        writeJson(outputDirectory.resolve("manifest.json"), manifest);

        assertThat(failures)
                .as("all real model responses must cross the trust boundary")
                .isEmpty();
    }

    private ObjectNode artifactBase(
            StoredArticle article, List<?> segments, EventExtractionPrompt prompt, String model) {
        var artifact = objectMapper.createObjectNode();
        artifact.put("model", model);

        var source = artifact.putObject("sourceArticle");
        source.put("id", article.id().toString());
        source.put("publisher", article.publisher());
        source.put("canonicalUrl", article.canonicalUrl());
        source.put("title", article.title());
        source.put("publishedAt", article.publishedAt().toString());
        source.put("language", article.language());
        source.put("contentLength", article.content().length());
        source.put("contentHash", article.extractionArticle().contentHash());

        var promptNode = artifact.putObject("prompt");
        promptNode.put("version", prompt.promptVersion());
        promptNode.put("systemInstructionSha256", sha256(prompt.systemInstruction()));
        promptNode.put("userMessage", prompt.userMessage());
        artifact.set("segments", objectMapper.valueToTree(segments));
        return artifact;
    }

    private void writeRawModelResponse(ObjectNode artifact, String raw) {
        if (raw == null) {
            artifact.putNull("rawModelText");
            artifact.putNull("rawModelResponse");
            return;
        }
        artifact.put("rawModelText", raw);
        try {
            artifact.set("rawModelResponse", objectMapper.readTree(raw));
        } catch (JacksonException exception) {
            artifact.putNull("rawModelResponse");
        }
    }

    private static void writeError(ObjectNode artifact, RuntimeException exception) {
        var error = artifact.putObject("error");
        error.put("type", exception.getClass().getName());
        error.put("message", exception.getMessage());
        if (exception instanceof InvalidEventExtractionResponseException invalid) {
            var violations = error.putArray("violations");
            invalid.violations().forEach(violations::add);
        }
        if (exception.getCause() != null) {
            error.put("causeType", exception.getCause().getClass().getName());
            error.put("causeMessage", exception.getCause().getMessage());
        }
    }

    private void writeJson(Path target, ObjectNode value) throws IOException {
        Files.writeString(
                target,
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(value),
                StandardCharsets.UTF_8);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private static List<UUID> articleIds() {
        var ids = List.of(environment("CHAINNEWS_DAY15_ARTICLE_IDS", DEFAULT_ARTICLE_IDS)
                        .split(","))
                .stream()
                .map(String::strip)
                .filter(value -> !value.isEmpty())
                .map(UUID::fromString)
                .toList();
        if (ids.isEmpty() || ids.size() > MAX_ARTICLES) {
            throw new IllegalArgumentException(
                    "CHAINNEWS_DAY15_ARTICLE_IDS must contain between 1 and " + MAX_ARTICLES + " IDs");
        }
        return ids;
    }

    private static Path outputDirectory() {
        return Path.of(environment("CHAINNEWS_DAY15_OUTPUT_DIR", DEFAULT_OUTPUT_DIRECTORY.toString()));
    }

    private static List<StoredArticle> loadArticles(List<UUID> articleIds) throws SQLException {
        var result = new ArrayList<StoredArticle>();
        try (var connection = DriverManager.getConnection(databaseUrl(), databaseUser(), databasePassword())) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            try (var statement = connection.prepareStatement("""
                    SELECT id,
                           publisher,
                           canonical_url,
                           title,
                           published_at,
                           language,
                           content
                    FROM articles
                    WHERE id = ?
                    """)) {
                for (var articleId : articleIds) {
                    statement.setObject(1, articleId);
                    try (var rows = statement.executeQuery()) {
                        if (!rows.next()) {
                            throw new IllegalStateException("Article not found: " + articleId);
                        }
                        result.add(new StoredArticle(
                                rows.getObject("id", UUID.class),
                                rows.getString("publisher"),
                                rows.getString("canonical_url"),
                                rows.getString("title"),
                                rows.getTimestamp("published_at").toInstant(),
                                rows.getString("language"),
                                rows.getString("content")));
                    }
                }
            } finally {
                connection.rollback();
            }
        }
        return List.copyOf(result);
    }

    private Persistence persistence() {
        if (!Boolean.parseBoolean(environment("CHAINNEWS_DAY15_PERSIST_RESULTS", "false"))) {
            return null;
        }

        var dataSource = databaseDataSource();
        Flyway.configure().dataSource(dataSource).load().migrate();
        var jdbcClient = JdbcClient.create(dataSource);
        return new Persistence(
                new JdbcExtractionResultStore(jdbcClient, objectMapper),
                new TransactionTemplate(new JdbcTransactionManager(dataSource)),
                jdbcClient);
    }

    private static DataSource databaseDataSource() {
        return new DriverManagerDataSource(databaseUrl(), databaseUser(), databasePassword());
    }

    private static String databaseUrl() {
        return environment("CHAINNEWS_POSTGRES_URL", "jdbc:postgresql://127.0.0.1:5432/chainnews");
    }

    private static String databaseUser() {
        return environment("CHAINNEWS_POSTGRES_USER", "postgres");
    }

    private static String databasePassword() {
        return environment("CHAINNEWS_POSTGRES_PASSWORD", "postgres");
    }

    private static String requiredEnvironment(String name) {
        var value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " must be set");
        }
        return value;
    }

    private static String environment(String name, String defaultValue) {
        var value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value.strip();
    }

    private record StoredArticle(
            UUID id,
            String publisher,
            String canonicalUrl,
            String title,
            Instant publishedAt,
            String language,
            String content) {

        private ArticleForExtraction extractionArticle() {
            return new ArticleForExtraction(id, title, publishedAt, language, content);
        }
    }

    private record StoredResult(UUID runId, String outcome) {}

    private record Persistence(
            JdbcExtractionResultStore store, TransactionTemplate transactions, JdbcClient jdbcClient) {

        private StoredResult save(ExtractionResult result) {
            var requestedRunId = UUID.randomUUID();
            var storedRunId =
                    Objects.requireNonNull(transactions.execute(status -> store.save(requestedRunId, result)));
            var counts = jdbcClient
                    .sql("""
                            SELECT r.mention_count,
                                   jsonb_array_length(r.result -> 'mentions'),
                                   COUNT(m.id)
                            FROM event_extraction_runs r
                            LEFT JOIN event_mentions m
                              ON m.extraction_run_id = r.id
                            WHERE r.id = :runId
                            GROUP BY r.id
                            """)
                    .param("runId", storedRunId)
                    .query((row, rowNumber) -> new int[] {row.getInt(1), row.getInt(2), row.getInt(3)})
                    .single();
            assertThat(counts)
                    .containsExactly(
                            result.mentions().size(),
                            result.mentions().size(),
                            result.mentions().size());
            return new StoredResult(storedRunId, requestedRunId.equals(storedRunId) ? "CREATED" : "REUSED");
        }
    }

    private static final class RecordingChatModel implements ChatModel {

        private final ChatModel delegate;
        private String rawResponse;

        private RecordingChatModel(ChatModel delegate) {
            this.delegate = delegate;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            var response = delegate.call(prompt);
            if (response != null && response.getResult() != null) {
                rawResponse = response.getResult().getOutput().getText();
            }
            return response;
        }

        @Override
        public ChatOptions getOptions() {
            return delegate.getOptions();
        }

        private String rawResponse() {
            return rawResponse;
        }

        private void reset() {
            rawResponse = null;
        }
    }
}
