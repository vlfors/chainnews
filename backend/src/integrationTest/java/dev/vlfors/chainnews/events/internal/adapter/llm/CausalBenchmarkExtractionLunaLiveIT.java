package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.CausalBenchmarkFixtures;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleForExtraction;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegment;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegmenter;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraftConverter;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionValidator;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractArticleEvents;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractedArticleDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRolePatchDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleRepairRequest;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractor;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractorMetadata;
import dev.vlfors.chainnews.events.internal.application.port.ModelTokenUsage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Opt-in live diagnostic for the extraction boundary only. It uses the production Luna prompt/decoder/validator,
 * but does not start ingestion, persistence, candidate generation, causal analysis, review or graph projection.
 */
@EnabledIfEnvironmentVariable(named = "CHAINNEWS_RUN_CAUSAL_EXTRACTION_DIAGNOSTIC", matches = "(?i)true")
class CausalBenchmarkExtractionLunaLiveIT {

    private static final String DEFAULT_MODEL = "openai/gpt-5.6-luna";
    private static final String DEFAULT_IDS = "T01,C01,H01,F01,E01";
    private static final Path DEFAULT_REPORT = Path.of("build", "benchmark-extraction-diagnostic", "results.json");

    private final ObjectMapper json =
            JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    @Test
    void diagnosesMissingBenchmarkEventsAtTheExtractionBoundary() throws Exception {
        var datasetPath = CausalBenchmarkFixtures.dataset(env("CHAINNEWS_BENCHMARK_SET", ""));
        var reportPath = Path.of(env("CHAINNEWS_EXTRACTION_DIAGNOSTIC_REPORT", DEFAULT_REPORT.toString()));
        var requestedIds = csv(env("CHAINNEWS_EXTRACTION_DIAGNOSTIC_IDS", DEFAULT_IDS));
        var maxUsd = Double.parseDouble(env("CHAINNEWS_EXTRACTION_DIAGNOSTIC_MAX_USD", "0.10"));
        var model = env("CHAINNEWS_EVENT_EXTRACTION_MODEL", DEFAULT_MODEL);
        var dataset = CausalBenchmarkFixtures.validatedDataset(datasetPath);
        var available = new LinkedHashSet<String>();
        dataset.path("articles").forEach(article -> available.add(article.path("id").asString()));
        if (requestedIds.isEmpty() || !available.containsAll(requestedIds)) {
            throw new IllegalArgumentException("Select existing v6 articles with CHAINNEWS_EXTRACTION_DIAGNOSTIC_IDS");
        }

        var productionExtractor = extractor(model);
        var rows = new ArrayList<Map<String, Object>>();
        var totalUsage = new ModelTokenUsage(0, 0, 0);
        RuntimeException failure = null;

        for (var articleNode : dataset.path("articles")) {
            var fixtureId = articleNode.path("id").asString();
            if (!requestedIds.contains(fixtureId)) continue;
            if (estimatedUsd(totalUsage) >= maxUsd) break;

            var recording = new RecordingExtractor(productionExtractor);
            var flow = new ExtractArticleEvents(
                    new ArticleSegmenter(),
                    recording,
                    new EventMentionDraftConverter(new EventMentionValidator()),
                    true);
            var row = new LinkedHashMap<String, Object>();
            row.put("id", fixtureId);
            row.put("title", articleNode.path("title").asString());
            row.put("content", articleNode.path("content").asString());
            row.put("expectedMentions", articleNode.path("expectedMentions"));
            try {
                var result = flow.execute(article(articleNode));
                totalUsage = ModelTokenUsage.plus(totalUsage, result.tokenUsage());
                row.put("passes", recording.passes());
                row.put("acceptedMentions", result.mentions());
                row.put("rejectedMentions", result.rejectedMentions());
                row.put("modelCalls", result.modelCalls());
                row.put("tokenUsage", result.tokenUsage());
                row.put("estimatedUsd", estimatedUsd(result.tokenUsage()));
                row.put("propositionFunnel", result.propositionFunnel());
                row.put("promptVersion", result.promptVersion());
                row.put("schemaVersion", result.schemaVersion());
            } catch (RuntimeException problem) {
                row.put("passes", recording.passes());
                row.put("failure", problem.getClass().getSimpleName() + ": " + String.valueOf(problem.getMessage()));
                failure = problem;
            }
            rows.add(row);
            if (failure != null) break;
        }

        var report = new LinkedHashMap<String, Object>();
        report.put("dataset", datasetPath.toString());
        report.put("model", model);
        report.put("requestedIds", requestedIds);
        report.put("pipelineStages", List.of("EXTRACTION_ONLY"));
        report.put("articles", rows);
        report.put("tokenUsage", totalUsage);
        report.put("estimatedUsd", estimatedUsd(totalUsage));
        report.put("maxUsd", maxUsd);
        Files.createDirectories(reportPath.toAbsolutePath().getParent());
        Files.writeString(reportPath, json.writeValueAsString(report));
        System.out.println("EXTRACTION DIAGNOSTIC: " + reportPath.toAbsolutePath());

        assertThat(rows).extracting(row -> row.get("id")).containsExactlyInAnyOrderElementsOf(requestedIds);
        assertThat(estimatedUsd(totalUsage)).isLessThanOrEqualTo(maxUsd);
        if (failure != null) throw failure;
    }

    private EventExtractor extractor(String model) {
        var extraction = new EventExtractionProperties(true, model, Duration.ofSeconds(180), 1);
        var openRouter = new OpenRouterProperties(
                env("CHAINNEWS_OPENROUTER_BASE_URL", OpenRouterProperties.DEFAULT_BASE_URL),
                required("CHAINNEWS_OPENROUTER_API_KEY"));
        var promptFactory = new EventExtractionPromptFactory(json, true);
        return new SpringAiEventExtractor(
                new OpenRouterChatModelConfiguration().openRouterChatModel(extraction, openRouter),
                promptFactory,
                new EventExtractionResponseDecoder(new EventExtractionJsonSchemaValidator(json, true), json),
                new RequiredRoleRepairPromptFactory(json, promptFactory),
                new RequiredRoleRepairResponseDecoder(json),
                model);
    }

    private static ArticleForExtraction article(JsonNode node) {
        return new ArticleForExtraction(
                UUID.randomUUID(),
                node.path("title").asString(),
                Instant.parse(node.path("publishedAt").asString()),
                node.path("language").asString("en"),
                node.path("content").asString());
    }

    private static Set<String> csv(String value) {
        return Arrays.stream(value.split(","))
                .map(String::strip)
                .filter(item -> !item.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static double estimatedUsd(ModelTokenUsage usage) {
        if (usage == null
                || usage.inputTokens() == null
                || usage.outputTokens() == null
                || usage.cachedInputTokens() == null) return Double.POSITIVE_INFINITY;
        var cached = Math.min(usage.inputTokens(), usage.cachedInputTokens());
        var uncached = usage.inputTokens() - cached;
        return (uncached * 0.20 + cached * 0.02 + usage.outputTokens() * 1.20) / 1_000_000.0;
    }

    private static String required(String name) {
        var value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " must be set");
        return value.strip();
    }

    private static String env(String name, String fallback) {
        var value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.strip();
    }

    private static final class RecordingExtractor implements EventExtractor {
        private final EventExtractor delegate;
        private final List<Map<String, Object>> passes = new ArrayList<>();

        private RecordingExtractor(EventExtractor delegate) {
            this.delegate = delegate;
        }

        List<Map<String, Object>> passes() {
            return List.copyOf(passes);
        }

        @Override
        public EventExtractorMetadata metadata() {
            return delegate.metadata();
        }

        @Override
        public ExtractedArticleDraft extract(ArticleForExtraction article, List<ArticleSegment> segments) {
            return recorded("INITIAL", () -> delegate.extract(article, segments));
        }

        @Override
        public boolean emptyResultRecoveryEnabled() {
            return delegate.emptyResultRecoveryEnabled();
        }

        @Override
        public ExtractedArticleDraft extractAfterEmptyResult(
                ArticleForExtraction article, List<ArticleSegment> segments) {
            return recorded("EMPTY_RECOVERY", () -> delegate.extractAfterEmptyResult(article, segments));
        }

        @Override
        public boolean mentionCoveragePassEnabled() {
            return delegate.mentionCoveragePassEnabled();
        }

        @Override
        public ExtractedArticleDraft extractMissingMentions(
                ArticleForExtraction article, List<ArticleSegment> segments, List<EventMentionDraft> extracted) {
            return recorded("COVERAGE", () -> delegate.extractMissingMentions(article, segments, extracted));
        }

        @Override
        public boolean causalEndpointRecoveryEnabled() {
            return delegate.causalEndpointRecoveryEnabled();
        }

        @Override
        public ExtractedArticleDraft recoverCausalEndpoints(
                ArticleForExtraction article, List<ArticleSegment> segments, List<EventMentionDraft> extracted) {
            return recorded(
                    "CAUSAL_ENDPOINT_RECOVERY", () -> delegate.recoverCausalEndpoints(article, segments, extracted));
        }

        @Override
        public List<RequiredRolePatchDraft> repairRequiredRoles(
                ArticleForExtraction article,
                List<ArticleSegment> segments,
                List<EventMentionDraft> extracted,
                List<RequiredRoleRepairRequest> requests) {
            return delegate.repairRequiredRoles(article, segments, extracted, requests);
        }

        @Override
        public RepairResponse repairRequiredRolesWithUsage(
                ArticleForExtraction article,
                List<ArticleSegment> segments,
                List<EventMentionDraft> extracted,
                List<RequiredRoleRepairRequest> requests) {
            var response = delegate.repairRequiredRolesWithUsage(article, segments, extracted, requests);
            var row = new LinkedHashMap<String, Object>();
            row.put("stage", "ROLE_REPAIR");
            row.put("patches", response.patches());
            row.put("usage", response.usage());
            passes.add(row);
            return response;
        }

        @Override
        public boolean propositionPassEnabled() {
            return delegate.propositionPassEnabled();
        }

        @Override
        public ExtractedArticleDraft extractPropositions(
                ArticleForExtraction article, List<ArticleSegment> segments, List<EventMentionDraft> mentions) {
            return recorded("PROPOSITION", () -> delegate.extractPropositions(article, segments, mentions));
        }

        private ExtractedArticleDraft recorded(String stage, Supplier<ExtractedArticleDraft> call) {
            var row = new LinkedHashMap<String, Object>();
            row.put("stage", stage);
            try {
                var result = call.get();
                row.put("mentions", result.mentions());
                row.put("relationClaims", result.relationClaims());
                row.put("usage", result.usage());
                passes.add(row);
                return result;
            } catch (RuntimeException failure) {
                row.put("failure", failure.getClass().getSimpleName() + ": " + String.valueOf(failure.getMessage()));
                passes.add(row);
                throw failure;
            }
        }
    }
}
