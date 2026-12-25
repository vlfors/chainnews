package dev.vlfors.chainnews;

import dev.vlfors.chainnews.candidates.targetrefresh.CandidateTargetRefresh;
import dev.vlfors.chainnews.causality.causalpaths.CausalPathOrchestration;
import dev.vlfors.chainnews.causality.runtimemanifest.EffectiveRuntimeManifestReader;
import dev.vlfors.chainnews.events.causalcontext.CausalAnalysisContextReader;
import dev.vlfors.chainnews.events.causalcontext.EventPairRequest;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractPersistedArticleEvents;
import dev.vlfors.chainnews.ingestion.internal.adapter.persistence.JdbcIngestionRunStore;
import dev.vlfors.chainnews.ingestion.internal.adapter.persistence.JdbcNewsSourceRepository;
import dev.vlfors.chainnews.ingestion.internal.application.IngestArticle;
import dev.vlfors.chainnews.ingestion.internal.application.port.FetchedArticle;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceDefinition;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceType;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsArticle;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPathReader;
import dev.vlfors.chainnews.validation.internal.application.port.MediatedCausalPathStore;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** Zero-provider end-to-end gate for the frozen implicit-causality v6 contract. */
@SpringBootTest
@Import({
    TestcontainersConfiguration.class,
    CausalBenchmarkImplicitScriptedIT.ScriptedProviders.class,
    CausalBenchmarkPathAdapters.Configuration.class
})
@ActiveProfiles("test")
@TestPropertySource(
        properties = {
            "chainnews.ingestion.outbox.enabled=true",
            "chainnews.events.extraction.enabled=true",
            "chainnews.events.extraction.model=scripted-extractor",
            "chainnews.events.extraction.propositions-v2-enabled=true",
            "chainnews.events.embedding.enabled=true",
            "chainnews.events.embedding.provider=ollama",
            "chainnews.events.embedding.model=scripted-embedding",
            "chainnews.events.embedding.model-version=scripted-1",
            "chainnews.events.embedding.expected-dimensions=64",
            "chainnews.causality.adjudication-enabled=true",
            "chainnews.causality.adjudication-shadow-mode=true",
            "chainnews.causality.final-verdict-v2-enabled=true",
            "chainnews.causality.standard-model-route=scripted-luna",
            "chainnews.causality.terra-model-route=scripted-terra",
            "chainnews.causality.sol-model-route=scripted-sol",
            "chainnews.validation.final-verdict-v2-enabled=true",
            "chainnews.validation.mediated-paths-enabled=true",
            "chainnews.candidates.proposition-v2-enabled=true",
            "chainnews.candidates.unknown-time-source-quota=10",
            "chainnews.candidates.impact-exposure-enabled=true",
            "chainnews.candidates.impact-exposure-quota=100",
            "chainnews.candidates.impact-exposure-top-n=100",
            "chainnews.candidates.worker-delay=PT1S",
            "chainnews.causality.worker-delay=PT1S",
            "chainnews.causality.group-quiet-period=PT5S",
            "chainnews.causality.group-max-wait=PT30S",
            "chainnews.causality.review-retry-base-delay=PT1S",
            "chainnews.causality.review-retry-max-delay=PT2S",
            "chainnews.causality.review-recall-audit-percent=100",
            "chainnews.causality.mediated-path-orchestration.enabled=true",
            "chainnews.causality.mediated-path-orchestration.manifest-enabled=false",
            "chainnews.causality.mediated-path-orchestration.worker-delay=PT0.25S"
        })
class CausalBenchmarkImplicitScriptedIT {
    private static final Duration ARTICLE_WAIT = Duration.ofMinutes(2);
    private static final Duration IDLE_WAIT = Duration.ofMinutes(8);
    private static final Duration POLL = Duration.ofSeconds(5);
    private static final Set<String> FINAL_STAGES = Set.of("DECIDED", "REVIEWED");

    @Autowired
    JdbcNewsSourceRepository sources;

    @Autowired
    JdbcIngestionRunStore runs;

    @Autowired
    IngestArticle ingestArticle;

    @Autowired
    ExtractPersistedArticleEvents extractArticleEvents;

    @Autowired
    JdbcClient db;

    @Autowired
    Driver neo4j;

    @Autowired
    CandidateTargetRefresh targetRefresh;

    @Autowired
    ScriptedBenchmarkChat chat;

    @Autowired
    ApplicationContext context;

    @Autowired
    Environment environment;

    @Autowired
    EffectiveRuntimeManifestReader runtimeManifests;

    @Autowired
    CausalAnalysisContextReader causalContext;

    @Autowired
    CausalPathOrchestration causalPaths;

    @Autowired
    CausalBenchmarkPathAdapters pathAdapters;

    @Autowired
    MediatedCausalPathReader mediatedPaths;

    @Test
    void frozenAndMetamorphicV6ReviewAdjacentLegsAndConfirmMechanismsWithoutExternalCalls() throws Exception {
        assertThat(environment.getActiveProfiles()).doesNotContain("openrouter");
        assertThat(context.getBeansOfType(OpenAiChatModel.class)).isEmpty();
        assertThat(context.getBeansOfType(ChatModel.class)).hasSize(1);

        var json =
                JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();
        var sourcePath = rel143DatasetPath();
        var frozen = sourcePath == null
                ? ScriptedBenchmarkChat.readSet()
                : ScriptedBenchmarkChat.readSet(sourcePath);
        var rel143Freeze = CausalBenchmarkRel143Freeze.applies(frozen)
                ? CausalBenchmarkRel143Freeze.require(sourcePath, rel143ManifestPath(sourcePath), frozen, json)
                : Map.<String, Object>of();
        var transformed = CausalBenchmarkMetamorphic.transform(
                frozen, 131L, JsonMapper.builder().build());
        var dataset = CausalBenchmarkSlice.implicitDiagnostic(transformed);
        assertThat(CausalBenchmarkSetValidator.validate(dataset)).isEmpty();
        assertThat(CausalBenchmarkMetamorphic.goldSemantics(transformed))
                .isEqualTo(CausalBenchmarkMetamorphic.goldSemantics(frozen));
        chat.useSlice(dataset);

        var manifest = CausalBenchmarkRunManifest.create(
                dataset,
                BenchmarkProviderMode.SCRIPTED,
                environment,
                false,
                "SYSTEM_UTC",
                "scripted-benchmark-chat-v1",
                runtimeManifests.current());
        var startedAt = Instant.now();
        var out = Path.of(
                        CausalBenchmarkRel143Freeze.applies(frozen)
                                ? "build/benchmark-scripted-rel143"
                                : "build/benchmark-scripted-v6")
                .resolve("run-"
                        + DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
                                .withZone(ZoneOffset.UTC)
                                .format(startedAt));
        Files.createDirectories(out);
        var articleIds = ingest(dataset);
        assertP06EndpointBinding(articleIds);
        var report = new CausalBenchmarkScriptedReport(db, neo4j);
        awaitExplicitDossiers(report, dataset, articleIds, Instant.now().plus(ARTICLE_WAIT));
        // The stable construction snapshot is reviewed before ordinary analysis is allowed to drain. This proves
        // that path completion does not depend on global IDLE, matching the live algorithm.
        var pathPreparation =
                awaitPathPreparation(report, dataset, articleIds, Instant.now().plus(IDLE_WAIT));
        var reservedPathBatch = pathPreparation.batch();
        var finalAudit = pathPreparation.audit();
        var models = new EnumMap<CausalBenchmarkFinalPathReviewExecutor.Role, String>(
                CausalBenchmarkFinalPathReviewExecutor.Role.class);
        models.put(CausalBenchmarkFinalPathReviewExecutor.Role.LUNA, "scripted-luna");
        models.put(CausalBenchmarkFinalPathReviewExecutor.Role.TERRA, "scripted-terra");
        models.put(CausalBenchmarkFinalPathReviewExecutor.Role.SOL, "scripted-sol");
        var finalPathOutcome = CausalBenchmarkFinalPathReviewCoordinator.execute(
                finalAudit,
                audit -> report.pairs(dataset, articleIds, audit),
                (round, batch) -> new CausalBenchmarkFinalPathReviewExecutor(
                                new CausalBenchmarkFinalPathReviewExecutor.JdbcDossierLoader(db, causalContext),
                                new CausalBenchmarkFinalPathReviewExecutor.SpringAiRoleReviewer(
                                        chat, json, models, Duration.ofSeconds(30)),
                                CausalBenchmarkFinalPathReviewExecutor.DispatchGate.open(),
                                new CausalBenchmarkFinalPathReviewExecutor.FileJournal(
                                        round == 1
                                                ? out.resolve("final-path-leg-reviews.json")
                                                : out.resolve(
                                                        "final-path-leg-reviews-round-%02d.json".formatted(round)),
                                        json),
                                json,
                                false)
                        .execute(batch));
        var finalPathReview = finalPathOutcome.execution();
        var firstStop = awaitIdle(articleIds, Instant.now().plus(IDLE_WAIT));
        var frozenRows = report.pairs(
                dataset, articleIds, report.finalPathAudit().withReviewedLegs(finalPathReview.reviewedLegs()));
        var savedMediatedPaths = CausalBenchmarkMediatedPathRecorder.schedule(
                frozenRows, causalPaths, pathAdapters, mediatedPaths, Instant.now());
        var frozenObservations = CausalBenchmarkV2Score.fromPairRows(frozenRows);
        var frozenScore = finishScore(frozen, dataset, frozenObservations, firstStop, report, articleIds);

        replayCandidateTargets();
        var metamorphicStop = awaitIdle(articleIds, Instant.now().plus(IDLE_WAIT));
        var metamorphicRows = report.pairs(
                dataset, articleIds, report.finalPathAudit().withReviewedLegs(finalPathReview.reviewedLegs()));
        var metamorphicObservations = CausalBenchmarkV2Score.fromPairRows(metamorphicRows);
        var metamorphicScore =
                finishScore(dataset, dataset, metamorphicObservations, metamorphicStop, report, articleIds);
        var stability = CausalBenchmarkV2Score.stability(frozenObservations, metamorphicObservations);
        var cost = report.costLedger(List.copyOf(articleIds.values()));
        CausalBenchmarkV2Score.applyCostReconciliationGate(frozenScore, cost);
        CausalBenchmarkV2Score.applyCostReconciliationGate(metamorphicScore, cost);
        var finishedAt = Instant.now();
        var frozenTopicReport = CausalBenchmarkRel143TopicReport.create(
                dataset,
                frozenRows,
                frozenScore,
                cost,
                firstStop,
                Duration.between(startedAt, finishedAt),
                CausalBenchmarkRel143TopicReport.Mode.SCRIPTED);
        var metamorphicTopicReport = CausalBenchmarkRel143TopicReport.create(
                dataset,
                metamorphicRows,
                metamorphicScore,
                cost,
                metamorphicStop,
                Duration.between(startedAt, finishedAt),
                CausalBenchmarkRel143TopicReport.Mode.SCRIPTED);

        var result = new LinkedHashMap<String, Object>();
        result.put("benchmark", dataset.path("version").asString());
        result.put("datasetVariant", CausalBenchmarkSlice.IMPLICIT_DIAGNOSTIC_VARIANT);
        result.put("providerMode", BenchmarkProviderMode.SCRIPTED.name());
        result.put("runManifest", manifest);
        if (!rel143Freeze.isEmpty()) result.put("rel143Freeze", rel143Freeze);
        result.put("startedAt", startedAt.toString());
        result.put("finishedAt", finishedAt.toString());
        result.put("frozenStopReason", firstStop);
        result.put("metamorphicStopReason", metamorphicStop);
        result.put("frozenPairs", frozenRows);
        result.put("metamorphicPairs", metamorphicRows);
        result.put(
                "preliminaryReservedPathBatch",
                reservedPathBatch.report("NOT_EXECUTED_RESERVATION_ONLY", List.of(), null));
        result.put("frozenFinalPathReviewBatch", finalPathReview.report());
        result.put(
                "frozenFinalPathReviewRounds",
                finalPathOutcome.rounds().stream()
                        .map(CausalBenchmarkFinalPathReviewExecutor.Execution::report)
                        .toList());
        result.put("savedMediatedPaths", savedMediatedPaths);
        result.put("causalPathMetrics", CausalPathContractMetrics.read(db));
        result.put("metamorphicFinalPathReviewBatch", finalPathReview.report());
        result.put("frozenScore", frozenScore);
        result.put("metamorphicScore", metamorphicScore);
        if (!frozenTopicReport.isEmpty()) result.put("frozenTopicReport", frozenTopicReport);
        if (!metamorphicTopicReport.isEmpty()) result.put("metamorphicTopicReport", metamorphicTopicReport);
        result.put("materialStability", stability);
        result.put("cost", cost);
        result.put("activeRelations", report.activeRelations());
        result.put("graph", report.graph());
        result.put("stages", chat.stages());
        result.put("mechanismDiagnostics", chat.mechanismDiagnostics());
        var results = out.resolve("results.json");
        Files.writeString(results, json.writeValueAsString(result));

        assertThat(firstStop).as("results %s", results).isEqualTo("IDLE");
        assertThat(metamorphicStop).as("results %s", results).isEqualTo("IDLE");
        assertThat(frozenScore.get("gatePass"))
                .as("%s", frozenScore.get("gateFailures"))
                .isEqualTo(true);
        assertThat(metamorphicScore.get("gatePass"))
                .as("%s", metamorphicScore.get("gateFailures"))
                .isEqualTo(true);
        assertThat(((Map<?, ?>) frozenScore.get("stageMetrics")).get("implicitPathCandidateRecall"))
                .isInstanceOfSatisfying(
                        Map.class,
                        metric -> assertThat(metric).containsEntry("correct", 4).containsEntry("total", 4));
        assertThat(((Map<?, ?>) frozenScore.get("stageMetrics")).get("implicitFinalDecisionRecall"))
                .isInstanceOfSatisfying(
                        Map.class,
                        metric -> assertThat(metric).containsEntry("correct", 4).containsEntry("total", 4));
        assertThat(((Map<?, ?>) metamorphicScore.get("stageMetrics")).get("implicitFinalDecisionRecall"))
                .isInstanceOfSatisfying(
                        Map.class,
                        metric -> assertThat(metric).containsEntry("correct", 4).containsEntry("total", 4));
        var bindingMetrics = (Map<?, ?>) frozenScore.get("stageMetrics");
        assertThat(bindingMetrics.get("propositionExtractionRecall"))
                .isEqualTo(Map.of("correct", 2, "total", 2, "fraction", "2/2", "ratio", 1.0));
        assertThat(bindingMetrics.get("endpointDiscoveryRecall"))
                .isEqualTo(Map.of("correct", 2, "total", 2, "fraction", "2/2", "ratio", 1.0));
        assertThat(bindingMetrics.get("candidateBindingRecall"))
                .isEqualTo(Map.of("correct", 2, "total", 2, "fraction", "2/2", "ratio", 1.0));
        assertThat(bindingMetrics.get("finalCanonicalBindingRecall"))
                .isEqualTo(Map.of("correct", 2, "total", 2, "fraction", "2/2", "ratio", 1.0));
        assertThat(stability).containsEntry("stable", true);
        assertThat(metamorphicRows).hasSize(10);
        assertThat(metamorphicRows.stream()
                        .filter(row -> !String.valueOf(row.get("id")).startsWith("N")))
                .hasSize(8)
                .allSatisfy(row -> {
                    assertThat(row.get("stage")).isIn(FINAL_STAGES);
                    assertThat(((Map<?, ?>) row.get("best")).get("verdict")).isNotEqualTo("NO_DECISION");
                });
        assertThat(metamorphicRows.stream().filter(row -> Boolean.TRUE.equals(row.get("proposition"))))
                .hasSize(2);
        assertThat(metamorphicRows.stream().filter(row -> "P06".equals(row.get("id"))))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row)
                            .containsEntry("proposition", true)
                            .containsEntry("endpointsPresent", true)
                            .containsEntry("candidateBinding", true)
                            .containsEntry("canonicalProposition", true)
                            .containsEntry("propositionFirstLoss", "NONE");
                    assertThat(((Map<?, ?>) row.get("best")).get("verdict"))
                            .isIn("ACCEPTED_POLICY", "ACCEPTED_LLM_SHADOW");
                    var request = new EventPairRequest(
                            UUID.fromString(String.valueOf(row.get("causeEventId"))),
                            UUID.fromString(String.valueOf(row.get("effectEventId"))));
                    assertThat(causalContext.findRelationClaims(List.of(request)))
                            .singleElement()
                            .satisfies(evidence -> assertThat(evidence.claims())
                                    .anySatisfy(claim -> assertThat(claim.quote())
                                            .contains("regulatory approval caused investors to reprice")));
                });
        assertThat(metamorphicRows.stream()
                        .filter(row -> String.valueOf(row.get("id")).startsWith("I")))
                .allSatisfy(row -> {
                    assertThat(row)
                            .containsEntry("finalPathAuditAccepted", true)
                            .containsEntry("finalPathAuditDecision", "PATH_CONFIRMED");
                    var pathAudit = (Map<?, ?>) row.get("finalPathAudit");
                    assertThat(pathAudit.get("status")).isEqualTo("FOUND");
                    assertThat(pathAudit.get("graphLoadedOnce")).isEqualTo(true);
                    assertThat(pathAudit.get("allLegsConfirmed")).isEqualTo(true);
                    assertThat(pathAudit.get("evidenceStatus")).isEqualTo("CONFIRMED");
                    assertThat((List<?>) pathAudit.get("reviewRequiredLegs")).isEmpty();
                    assertThat(((Number) pathAudit.get("hopCount")).intValue()).isBetween(2, 4);
                });
        assertThat(finalPathReview.report()).containsEntry("status", "READY").containsEntry("execution", "COMPLETED");
        assertThat(((Number) finalPathReview.report().get("confirmedLegCount")).longValue())
                .isGreaterThanOrEqualTo(8L);
        assertThat(savedMediatedPaths).hasSize(4);
        assertThat(cost)
                .containsEntry("costStatus", "VERIFIED_ZERO_EXTERNAL_CALLS")
                .containsEntry("externalProviderAttemptEvents", 0L);
        assertThat(report.activeRelations()).isZero();
        assertThat(report.graph().get("causalEdges")).isEqualTo(0L);
        assertThat(chat.failures()).isEmpty();
        if (!frozenTopicReport.isEmpty()) {
            assertThat(frozenTopicReport).containsEntry("gatePass", true);
            assertThat(metamorphicTopicReport).containsEntry("gatePass", true);
        }
    }

    private static Path rel143DatasetPath() {
        var value = System.getenv("CHAINNEWS_REL143_BENCHMARK_SET");
        return value == null || value.isBlank() ? null : Path.of(value.strip());
    }

    private static Path rel143ManifestPath(Path datasetPath) {
        var value = System.getenv("CHAINNEWS_REL143_BENCHMARK_MANIFEST");
        return value == null || value.isBlank()
                ? CausalBenchmarkRel143Freeze.defaultManifest(datasetPath)
                : Path.of(value.strip());
    }

    private Map<String, Object> finishScore(
            JsonNode scoringDataset,
            JsonNode runtimeDataset,
            List<CausalBenchmarkV2Score.Observation> observations,
            String stop,
            CausalBenchmarkScriptedReport report,
            Map<String, UUID> articleIds) {
        var score = CausalBenchmarkV2Score.finish(CausalBenchmarkV2Score.score(scoringDataset, observations), stop);
        var relationIds = db.sql("SELECT relation_id::text FROM event_relations")
                .query(String.class)
                .list();
        CausalBenchmarkV2Score.applyShadowGate(
                score,
                0,
                0,
                report.activeRelations(),
                ((Number) report.graph().get("causalEdges")).longValue(),
                relationIds);
        CausalBenchmarkV2Score.applyUnexpectedAcceptGate(
                score, report.acceptedRelationAudit(runtimeDataset, articleIds).unexpected());
        CausalBenchmarkV2Score.applyTechnicalCompletionGate(score, BenchmarkTechnicalCompletion.read(db));
        CausalBenchmarkV2Score.applyStrictQualityGate(score);
        return score;
    }

    private void replayCandidateTargets() {
        var targets = db.sql("""
                SELECT facts.event_id, coalesce(max(run.target_generation), 0) AS generation
                FROM candidate_event_facts facts
                LEFT JOIN candidate_search_runs run ON run.target_event_id=facts.event_id
                GROUP BY facts.event_id
                """)
                .query((row, number) -> Map.entry(row.getObject("event_id", UUID.class), row.getLong("generation")))
                .list();
        for (var target : targets) {
            targetRefresh.request(target.getKey(), target.getValue(), UUID.randomUUID(), UUID.randomUUID());
        }
    }

    private Map<String, UUID> ingest(JsonNode dataset) throws InterruptedException {
        var sourceId = sources.registerAndRequireEnabled(new NewsSourceDefinition(
                "scripted-implicit-" + UUID.randomUUID().toString().substring(0, 8),
                "Scripted implicit benchmark",
                NewsSourceType.GOOGLE_NEWS_RSS));
        var runId = runs.start(sourceId, NewsQuery.us("scripted implicit benchmark"), UUID.randomUUID());
        var ids = new LinkedHashMap<String, UUID>();
        for (var article : dataset.path("articles")) {
            var key = article.path("id").asString();
            var url = URI.create(dataset.path("urlBase").asString() + key.toLowerCase() + "-" + UUID.randomUUID());
            ingestArticle.execute(
                    sourceId,
                    runId,
                    UUID.randomUUID(),
                    FetchedArticle.withoutPayload(new NewsArticle(
                            "benchmark-" + key + "-" + url.getPath().hashCode(),
                            url,
                            url,
                            article.path("title").asString(),
                            dataset.path("publisher").asString(),
                            Instant.parse(article.path("publishedAt").asString()),
                            article.path("content").asString(),
                            "en")));
            var id = db.sql("SELECT id FROM articles WHERE canonical_url = :url")
                    .param("url", url.toString())
                    .query(UUID.class)
                    .single();
            ids.put(key, id);
            chat.registerArticle(key, id);
            extractArticleEvents.execute(id, UUID.randomUUID());
            awaitResolved(id);
            db.sql("""
                    SELECT DISTINCT a.event_id::text AS event_id, e.canonical_type
                    FROM event_extraction_runs r
                    JOIN event_mentions m ON m.extraction_run_id = r.id
                    JOIN event_mention_assignments a ON a.mention_id = m.id AND a.active
                    JOIN events e ON e.id = a.event_id
                    WHERE r.article_id = :id
                    """)
                    .param("id", id)
                    .query((row, number) -> Map.entry(row.getString("event_id"), row.getString("canonical_type")))
                    .list()
                    .forEach(event -> chat.registerEvent(key, event.getKey(), event.getValue()));
        }
        runs.complete(runId, ids.size(), ids.size(), 0, 0);
        return ids;
    }

    /** REL-140: the recovered causal endpoint must bind before candidate generation and dossier assembly. */
    private void assertP06EndpointBinding(Map<String, UUID> articles) {
        var sourceArticle = articles.get("E03");
        var claimArticle = articles.get("E04");
        if (sourceArticle == null || claimArticle == null) return;
        var rows = db.sql("""
                SELECT r.article_id, m.id AS mention_id, m.statement, a.event_id,
                       d.outcome, d.reason, d.source_facts::text,
                       d.candidate_snapshot::text, d.verification_results::text
                FROM event_mentions m
                JOIN event_extraction_runs r ON r.id=m.extraction_run_id
                LEFT JOIN event_mention_assignments a ON a.mention_id=m.id AND a.active
                LEFT JOIN LATERAL (
                    SELECT outcome, reason, source_facts, candidate_snapshot, verification_results
                    FROM event_resolution_decisions decision
                    WHERE decision.mention_id=m.id
                    ORDER BY decision.created_at DESC, decision.id DESC LIMIT 1
                ) d ON true
                WHERE r.article_id IN (:articles)
                  AND m.event_type='REGULATORY_DECISION'
                ORDER BY r.article_id, m.id
                """)
                .param("articles", List.of(sourceArticle, claimArticle))
                .query((row, number) -> Map.<String, Object>of(
                        "articleId", row.getObject("article_id", UUID.class),
                        "mentionId", row.getObject("mention_id", UUID.class),
                        "statement", row.getString("statement"),
                        "eventId", row.getObject("event_id", UUID.class),
                        "outcome", row.getString("outcome"),
                        "reason", row.getString("reason"),
                        "sourceFacts", String.valueOf(row.getString("source_facts")),
                        "candidateSnapshot", String.valueOf(row.getString("candidate_snapshot")),
                        "verificationResults", String.valueOf(row.getString("verification_results"))))
                .list();
        assertThat(rows).as("P06 endpoint binding diagnostics: %s", rows).hasSize(2);
        assertThat(rows.stream().map(row -> row.get("eventId")).distinct())
                .as("P06 endpoint binding diagnostics: %s", rows)
                .hasSize(1);
    }

    /** Global queue idleness can race a just-published open hypothesis; REL-140 waits on the required artifact. */
    private void awaitExplicitDossiers(
            CausalBenchmarkScriptedReport report, JsonNode dataset, Map<String, UUID> articles, Instant deadline)
            throws InterruptedException {
        var explicitIds = new HashSet<String>();
        dataset.path("pairs").forEach(pair -> {
            if (pair.path("explicitEndToEndClaim").asBoolean(false)) {
                explicitIds.add(pair.path("id").asString());
            }
        });
        while (Instant.now().isBefore(deadline)) {
            var explicit = report.pairs(dataset, articles, report.finalPathAudit()).stream()
                    .filter(row -> explicitIds.contains(String.valueOf(row.get("id"))))
                    .toList();
            if (explicit.size() == explicitIds.size()
                    && explicit.stream()
                            .allMatch(row -> Boolean.TRUE.equals(row.get("canonicalProposition"))
                                    && FINAL_STAGES.contains(String.valueOf(row.get("stage"))))) {
                return;
            }
            Thread.sleep(500);
        }
        var rows = report.pairs(dataset, articles, report.finalPathAudit()).stream()
                .filter(row -> explicitIds.contains(String.valueOf(row.get("id"))))
                .toList();
        var work = db.sql("""
                SELECT work.hypothesis_id || ':v' || work.hypothesis_version || ':' || work.action || ':'
                       || work.status || ':' || coalesce(work.completion_code, work.last_error_code, '-')
                       || ':current=v' || current.hypothesis_version
                       || ':sameMaterial=' || (version.material_fingerprint=current.material_fingerprint)
                FROM causal_open_hypothesis_work work
                JOIN causal_open_hypothesis_versions version
                  ON version.hypothesis_id=work.hypothesis_id
                 AND version.hypothesis_version=work.hypothesis_version
                JOIN causal_open_hypothesis_current current ON current.hypothesis_id=work.hypothesis_id
                ORDER BY work.registered_at, work.hypothesis_id
                """).query(String.class).list();
        throw new AssertionError(
                "explicit causal dossiers did not complete: " + rows + "; work=" + work + "; " + report.backlog());
    }

    private void awaitResolved(UUID articleId) throws InterruptedException {
        var deadline = System.nanoTime() + ARTICLE_WAIT.toNanos();
        while (System.nanoTime() < deadline) {
            if (!chat.failures().isEmpty()) {
                throw new IllegalStateException("scripted model failed for " + articleId + ": " + chat.failures());
            }
            var failed = db.sql("SELECT count(*) FROM articles WHERE id = :id AND processing_state = 'FAILED'")
                    .param("id", articleId)
                    .query(Long.class)
                    .single();
            if (failed > 0) throw new IllegalStateException("extraction failed for " + articleId);
            var extractionRuns = db.sql("SELECT count(*) FROM event_extraction_runs WHERE article_id = :id")
                    .param("id", articleId)
                    .query(Long.class)
                    .single();
            var mentions = db.sql("""
                    SELECT count(*) FROM event_mentions m
                    JOIN event_extraction_runs r ON r.id = m.extraction_run_id
                    WHERE r.article_id = :id
                    """).param("id", articleId).query(Long.class).single();
            var decisions = db.sql("""
                    SELECT count(DISTINCT d.mention_id) FROM event_resolution_decisions d
                    JOIN event_mentions m ON m.id = d.mention_id
                    JOIN event_extraction_runs r ON r.id = m.extraction_run_id
                    WHERE r.article_id = :id
                    """).param("id", articleId).query(Long.class).single();
            if (extractionRuns > 0 && decisions >= mentions) return;
            Thread.sleep(250);
        }
        throw new IllegalStateException("article did not resolve: " + articleId + " stages " + chat.stages());
    }

    private String awaitIdle(Map<String, UUID> articles, Instant deadline) throws InterruptedException {
        String previous = null;
        var tracker = new BenchmarkProgress();
        while (Instant.now().isBefore(deadline)) {
            Thread.sleep(POLL.toMillis());
            var activity = BenchmarkActivity.read(db);
            var unextracted = db.sql("""
                    SELECT count(*) FROM articles a WHERE a.id IN (:ids)
                      AND NOT EXISTS (SELECT 1 FROM event_extraction_runs r WHERE r.article_id = a.id)
                    """)
                    .param("ids", articles.values())
                    .query(Long.class)
                    .single();
            var progress = activity.progress().toString();
            var changed = previous == null || !progress.equals(previous);
            var decision = tracker.observe(activity.runnable(), activity.leased(), unextracted, changed);
            previous = progress;
            if ("IDLE".equals(decision))
                return count("SELECT count(*) FROM event_mention_assignments") == 0 ? "NO_EVENTS_RESOLVED" : "IDLE";
            if ("STALLED".equals(decision)) return "STALLED";
        }
        return "TIMEOUT";
    }

    private PathPreparation awaitPathPreparation(
            CausalBenchmarkScriptedReport report, JsonNode dataset, Map<String, UUID> articles, Instant deadline)
            throws InterruptedException {
        var required = new HashSet<String>();
        dataset.path("pairs").forEach(pair -> {
            if ("IMPLICIT_MECHANISM".equals(pair.path("inferenceMode").asString())) {
                required.add(pair.path("id").asString());
            }
        });
        String stableFingerprint = null;
        var stablePolls = 0;
        while (Instant.now().isBefore(deadline)) {
            var activity = BenchmarkActivity.read(db);
            var preparatory = List.of("OUTBOX", "CANDIDATE_REFRESH", "IMPACT_SIGNATURE", "OPEN_HYDRATION").stream()
                    .map(activity.stages()::get)
                    .filter(Objects::nonNull)
                    .mapToLong(stage -> stage.runnable() + stage.leased())
                    .sum();
            if (preparatory == 0) {
                // The graph itself is intentionally not loaded in this polling loop. Only the cheap construction
                // fingerprint is observed; one preliminary snapshot is loaded after stabilization for reservation.
                var candidateFingerprint = db.sql("""
                        SELECT count(*)::text || ':' || coalesce(max(created_at)::text, '-')
                        FROM candidate_selection_results
                        """).query(String.class).single();
                var fingerprint = candidateFingerprint;
                if (fingerprint.equals(stableFingerprint)) stablePolls++;
                else {
                    stableFingerprint = fingerprint;
                    stablePolls = 1;
                }
                if (stablePolls >= BenchmarkProgress.QUIET_POLLS) {
                    var audit = report.finalPathAudit();
                    var rows = report.pairs(dataset, articles, audit);
                    var found = rows.stream()
                            .filter(row -> required.contains(String.valueOf(row.get("id"))))
                            .filter(row -> row.get("finalPathAudit") instanceof Map<?, ?> path
                                    && "FOUND".equals(path.get("status")))
                            .map(row -> String.valueOf(row.get("id")))
                            .collect(Collectors.toSet());
                    var batch = CausalBenchmarkFinalPathAudit.reservationReviewBatch(rows);
                    if (required.isEmpty() || !found.containsAll(required) || !batch.required()) {
                        throw new IllegalStateException("stable construction snapshot is missing required paths: "
                                + "required=" + required + ", found=" + found + ", legs="
                                + batch.legs().size());
                    }
                    return new PathPreparation(audit, batch);
                }
            } else {
                stableFingerprint = null;
                stablePolls = 0;
            }
            Thread.sleep(POLL.toMillis());
        }
        throw new IllegalStateException("final-path construction snapshot did not stabilize");
    }

    private record PathPreparation(
            CausalBenchmarkFinalPathAudit audit, CausalBenchmarkFinalPathAudit.ReviewBatch batch) {}

    private long count(String sql) {
        return db.sql(sql).query(Long.class).single();
    }

    @TestConfiguration
    static class ScriptedProviders {
        @Bean
        ScriptedBenchmarkChat scriptedBenchmarkChat() {
            return new ScriptedBenchmarkChat(ScriptedBenchmarkChat.readSet());
        }

        @Bean
        EmbeddingModel scriptedBenchmarkEmbeddings() {
            return new ScriptedBenchmarkChat.Embeddings();
        }
    }
}
