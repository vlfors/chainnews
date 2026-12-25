package dev.vlfors.chainnews;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateEventFactsStore;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateRankingPolicy;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateTypePolicy;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateCoverageReport;
import dev.vlfors.chainnews.causality.causalpaths.CausalPathOrchestration;
import dev.vlfors.chainnews.causality.internal.application.analysis.BenchmarkCost;
import dev.vlfors.chainnews.causality.internal.domain.TechnicalFailure;
import dev.vlfors.chainnews.causality.runtimemanifest.EffectiveRuntimeManifestReader;
import dev.vlfors.chainnews.events.causalcontext.CausalAnalysisContextReader;
import dev.vlfors.chainnews.events.causalcontext.EventPairRequest;
import dev.vlfors.chainnews.ingestion.internal.adapter.persistence.JdbcIngestionRunStore;
import dev.vlfors.chainnews.ingestion.internal.adapter.persistence.JdbcNewsSourceRepository;
import dev.vlfors.chainnews.ingestion.internal.application.FetchNews;
import dev.vlfors.chainnews.ingestion.internal.application.IngestArticle;
import dev.vlfors.chainnews.ingestion.internal.application.port.FetchedArticle;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceDefinition;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceType;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsArticle;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPathReader;
import dev.vlfors.chainnews.validation.internal.application.port.MediatedCausalPathStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.neo4j.driver.Driver;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.math.BigDecimal;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Live causal benchmark: synthetic articles with known causal links travel the full production pipeline
 * (ingestion, outbox, Kafka, LLM extraction, event resolution, candidate search, Luna analysis, validation,
 * Terra/Sol review in shadow mode, Neo4j) inside isolated Testcontainers. Real OpenRouter models are used.
 *
 * <p>Run only on purpose: {@code CHAINNEWS_CAUSAL_BENCHMARK=true} and {@code CHAINNEWS_OPENROUTER_API_KEY}.
 * The run stops when the pipeline is idle or when its USD or provider-call ceiling is reached. Pair, channel,
 * token, runtime and round ceilings are deliberately disabled for business-rule validation. Results go to
 * {@code CHAINNEWS_BENCHMARK_DIR}/run-&lt;timestamp&gt;/results.json; the API key is never written.</p>
 *
 * <p>Temporary pipeline-stabilization mode: Terra and Sol remain separate review tiers for workflow/audit
 * semantics, but extraction, analysis and both review tiers call {@code openai/gpt-5.6-luna} through the shared
 * OpenRouter model. Terra provider failover is disabled in this test so it cannot rewrite Luna to a provider-specific
 * Terra model. Production role routing is unchanged.</p>
 */
@EnabledIfEnvironmentVariable(named = "CHAINNEWS_CAUSAL_BENCHMARK", matches = "(?i)true")
@SpringBootTest(
        properties = {
            "chainnews.ingestion.outbox.enabled=true",
            "chainnews.events.canonical-entities.enabled=true",
            "chainnews.events.extraction.enabled=true",
            "chainnews.events.extraction.model=${CHAINNEWS_BENCHMARK_LUNA_MODEL:openai/gpt-5.6-luna}",
            "chainnews.causality.standard-model-route=${CHAINNEWS_BENCHMARK_LUNA_MODEL:openai/gpt-5.6-luna}",
            "chainnews.causality.adjudication-enabled=true",
            "chainnews.causality.adjudication-shadow-mode=true",
            "chainnews.causality.terra-routing.enabled=false",
            // The shared test profile uses PT0S for deterministic unit tests. A paid live run must keep
            // an explicit non-zero settling window even when the launcher supplies no timing overrides.
            "chainnews.causality.group-quiet-period=${CHAINNEWS_CAUSALITY_GROUP_QUIET_PERIOD:PT5S}",
            "chainnews.causality.group-max-wait=${CHAINNEWS_CAUSALITY_GROUP_MAX_WAIT:PT30S}",
            "chainnews.causality.terra-model-route=${CHAINNEWS_BENCHMARK_LUNA_MODEL:openai/gpt-5.6-luna}",
            "chainnews.causality.sol-model-route=${CHAINNEWS_BENCHMARK_LUNA_MODEL:openai/gpt-5.6-luna}",
            // Event resolution (EventMention -> Event) only runs with embeddings; same model as the Day 17 live runs.
            "chainnews.events.embedding.enabled=true",
            "chainnews.events.embedding.model=${CHAINNEWS_EVENT_EMBEDDING_MODEL:openai/text-embedding-3-small}",
            "chainnews.events.embedding.model-version=${CHAINNEWS_EVENT_EMBEDDING_MODEL_VERSION:openai-text-embedding-3-small-2024-01}",
            "chainnews.events.embedding.expected-dimensions=${CHAINNEWS_EVENT_EMBEDDING_DIMENSIONS:1536}",
            // A transient embedding failure must be retried inside the same paid run. Without the reprocessor,
            // the preparation gate can wait forever after Kafka exhausts its immediate retries.
            "chainnews.events.resolution.reprocessing.enabled=true",
            "chainnews.events.resolution.reprocessing.poll-interval=10s",
            "chainnews.events.resolution.reprocessing.initial-delay=10s",
            "chainnews.ingestion.outbox.retention.enabled=false",
            "chainnews.events.inbox-retention.enabled=false",
            // v2 flow under test. Shadow stays on, so a verdict is recorded and does not activate an edge.
            "chainnews.events.extraction.propositions-v2-enabled=true",
            "chainnews.events.time.temporal-evidence-v2-enabled=true",
            "chainnews.candidates.proposition-v2-enabled=true",
            "chainnews.candidates.unknown-time-source-quota=10",
            "chainnews.candidates.impact-exposure-enabled=true",
            "chainnews.candidates.impact-exposure-quota=10",
            "chainnews.causality.final-verdict-v2-enabled=true",
            "chainnews.validation.final-verdict-v2-enabled=true",
            "chainnews.validation.revision-v2-enabled=true",
            "chainnews.validation.mediated-paths-enabled=true",
            "chainnews.causality.mediated-path-orchestration.enabled=true",
            "chainnews.causality.mediated-path-orchestration.manifest-enabled=false",
            "chainnews.causality.mediated-path-orchestration.worker-delay=PT0.25S"
        })
@Import({TestcontainersConfiguration.class, CausalBenchmarkPathAdapters.Configuration.class})
@ActiveProfiles({"test", "openrouter"})
class CausalBenchmarkLiveIT {
    private static final Duration POLL = Duration.ofSeconds(10);

    @Autowired
    JdbcNewsSourceRepository sources;

    @Autowired
    JdbcIngestionRunStore runs;

    @Autowired
    IngestArticle ingestArticle;

    @Autowired
    JdbcClient db;

    @Autowired
    Driver neo4j;

    @Autowired
    Environment environment;

    @Autowired
    EffectiveRuntimeManifestReader runtimeManifests;

    @Autowired
    CandidateEventFactsStore candidateFacts;

    @Autowired
    CandidateRankingPolicy rankingPolicy;

    @Autowired
    CandidateTypePolicy typePolicy;

    @Autowired
    FetchNews fetchNews;

    @Autowired
    CausalAnalysisContextReader causalContext;

    @Autowired
    CausalPathOrchestration causalPaths;

    @Autowired
    CausalBenchmarkPathAdapters pathAdapters;

    @Autowired
    MediatedCausalPathReader mediatedPaths;

    private final ObjectMapper json =
            JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();
    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final List<Map<String, Object>> timeline = new ArrayList<>();
    private BenchmarkSleepInhibitor sleepInhibitor;
    private BenchmarkProviderUsageGuard providerUsageGuard;
    private Duration providerUsageRequestTimeout = Duration.ofSeconds(5);

    @AfterEach
    void resetPaidDispatchFence() {
        try {
            if (sleepInhibitor != null) sleepInhibitor.close();
        } finally {
            BenchmarkDispatchFence.reset();
        }
    }

    @Test
    void benchmark() throws Exception {
        var provider = BenchmarkProviderMode.parse(
                env("CHAINNEWS_BENCHMARK_PROVIDER", BenchmarkProviderMode.LIVE_OPENROUTER.name()));
        if (provider != BenchmarkProviderMode.LIVE_OPENROUTER) {
            throw new IllegalStateException("CausalBenchmarkLiveIT refuses provider " + provider
                    + "; scripted runs use CausalBenchmarkImplicitScriptedIT and do not open a provider client");
        }
        sleepInhibitor = BenchmarkSleepInhibitor.acquire();
        mark("sleep-inhibited", sleepInhibitor.report());
        var queries = env("CHAINNEWS_BENCHMARK_QUERIES", "");
        if (!queries.isBlank()) {
            newsStream(queries);
            return;
        }
        var datasetPath = CausalBenchmarkFixtures.dataset(env("CHAINNEWS_BENCHMARK_SET", ""));
        var sourceDataset = CausalBenchmarkFixtures.validatedDataset(datasetPath);
        var sourceDatasetSha256 = sha256(sourceDataset.toString());
        var rel143Freeze = CausalBenchmarkRel143Freeze.applies(sourceDataset)
                ? CausalBenchmarkRel143Freeze.require(datasetPath, rel143ManifestPath(datasetPath), sourceDataset, json)
                : Map.<String, Object>of();
        var scope = BenchmarkScope.parse(env("CHAINNEWS_BENCHMARK_SCOPE", "DIAGNOSTIC"));
        var offlineResult = requiredPath("CHAINNEWS_BENCHMARK_OFFLINE_RESULT");
        var offlineGate = rel143Freeze.isEmpty()
                ? CausalBenchmarkLiveGate.requireOffline(offlineResult, json)
                : CausalBenchmarkLiveGate.requireRel143Offline(offlineResult, sourceDatasetSha256, json);
        var diagnosticGate = scope == BenchmarkScope.FULL
                ? CausalBenchmarkLiveGate.requireDiagnostic(
                        requiredPath("CHAINNEWS_BENCHMARK_DIAGNOSTIC_RESULT"), sourceDatasetSha256, json)
                : null;
        CausalBenchmarkLiveGate.requireLunaOnly(
                extractionModels(),
                Boolean.parseBoolean(environment.getProperty("chainnews.causality.terra-routing.enabled", "false")));
        var dataset = scope == BenchmarkScope.DIAGNOSTIC
                ? CausalBenchmarkSlice.implicitDiagnostic(sourceDataset)
                : sourceDataset;
        var diagnosticZeroQuiet = Boolean.parseBoolean(env("CHAINNEWS_BENCHMARK_DIAGNOSTIC_ZERO_QUIET", "false"));
        var runManifest = CausalBenchmarkRunManifest.create(
                dataset, provider, environment, diagnosticZeroQuiet, "SYSTEM_UTC", "none", runtimeManifests.current());
        CausalBenchmarkRunManifest.validatePaid(runManifest);
        var outDir = Path.of(env("CHAINNEWS_BENCHMARK_DIR", CausalBenchmarkFixtures.reportRoot(datasetPath).toString()))
                .resolve("run-"
                        + DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
                                .withZone(ZoneOffset.UTC)
                                .format(Instant.now()));
        Files.createDirectories(outDir);
        var paidLimits = paidLimits();
        if (!rel143Freeze.isEmpty() && paidLimits.maxUsd() > 2.0) {
            throw new IllegalStateException("REL-143 owner authorization caps the shared run at USD 2");
        }
        BenchmarkDispatchFence.configure(paidLimits.fenceLimits());
        BenchmarkDispatchFence.pausePaidAnalysis();
        var maxUsd = paidLimits.dispatchStopUsd();
        frozenPrices = frozenPrices();
        if (Boolean.parseBoolean(env("CHAINNEWS_BENCHMARK_REQUIRE_FROZEN_PRICES", "true"))) {
            BenchmarkCost.requirePrices(frozenPrices, expectedPriceKeys());
        }
        providerUsageGuard = providerUsageGuard(paidLimits);
        var startedAt = Instant.now();
        var initialUsage = usageCheck("START");
        if (initialUsage.unavailableUnsafe()) {
            throw new IllegalStateException("provider usage and locally priced observed usage are unavailable; "
                    + "the USD limit cannot be enforced");
        }
        var usageBefore = initialUsage.usageUsd();
        mark("start", Map.of("usageBefore", String.valueOf(usageBefore), "limits", paidLimits.report()));

        var finalPathResume = env("CHAINNEWS_BENCHMARK_FINAL_PATH_RESUME", "").strip();
        if (!finalPathResume.isEmpty()) {
            resumeFinalPathOnly(
                    Path.of(finalPathResume),
                    outDir,
                    dataset,
                    scope,
                    sourceDatasetSha256,
                    runManifest,
                    paidLimits,
                    offlineGate,
                    diagnosticGate,
                    startedAt,
                    usageBefore);
            return;
        }

        var preflight = extractionPreflight(dataset);
        if ("FAILED".equals(preflight.get("outcome"))) {
            BenchmarkDispatchFence.close();
            var usageAfter = usage("EXTRACTION_PREFLIGHT_FINISH");
            var finishedAt = Instant.now();
            var result = new LinkedHashMap<String, Object>();
            result.put("benchmark", dataset.path("version").asString());
            result.put("benchmarkScope", scope.name());
            result.put("sourceDatasetSha256", sourceDatasetSha256);
            result.put("providerMode", BenchmarkProviderMode.LIVE_OPENROUTER.name());
            result.put("sleepInhibition", sleepInhibitor.report());
            result.put("providerUsageGuard", providerUsageGuard.report());
            result.put("runManifest", runManifest);
            if (!rel143Freeze.isEmpty()) result.put("rel143Freeze", rel143Freeze);
            result.put("runId", outDir.getFileName().toString());
            result.put("synthetic", true);
            result.put("startedAt", startedAt.toString());
            result.put("finishedAt", finishedAt.toString());
            result.put("stopReason", "EXTRACTION_PREFLIGHT_FAILED");
            result.put("models", extractionModels());
            result.put("paidLimits", paidLimits.report());
            result.put("paidDispatch", dispatchReport());
            result.put("offlineGate", offlineGate);
            if (diagnosticGate != null) result.put("diagnosticGate", diagnosticGate);
            result.put("extractionPreflight", preflight);
            result.put("extractionFailures", List.of(preflight));
            result.put(
                    "openRouterUsdSpent", usageBefore == null || usageAfter == null ? null : usageAfter - usageBefore);
            Files.writeString(outDir.resolve("results.json"), json.writeValueAsString(result));
            System.out.println(
                    "BENCHMARK RESULTS: " + outDir.resolve("results.json").toAbsolutePath());
            return;
        }

        var articleIds = ingest(dataset);
        var inputClosedAt = Instant.now();
        mark("ingested", Map.of("articles", articleIds.size()));

        var preparation = awaitPreparation(articleIds, usageBefore, maxUsd);
        CandidateManifest frozenManifest = null;
        Map<String, Object> datasetPreflight = Map.of("outcome", "NOT_RUN", "reason", "PREPARATION_NOT_READY");
        Map<String, Object> admissionPreflight = Map.of("outcome", "NOT_RUN", "reason", "ANALYSIS_NOT_READY");
        BenchmarkWindow.Outcome stop;
        CausalBenchmarkFinalPathAudit finalPathAudit = null;
        CausalBenchmarkFinalPathReviewExecutor.Execution finalPathReview = null;
        var finalPathFlowDecision = CausalBenchmarkRunGovernor.Decision.proceed(null);
        List<Map<String, Object>> finalPathReviewRounds = List.of();
        List<Map<String, Object>> savedMediatedPaths = List.of();
        var finalPathGraphLoadCount = 0;
        List<Map<String, Object>> pairRows = null;
        if (preparation.ready()) {
            frozenManifest = candidateManifest();
            Files.writeString(
                    outDir.resolve("candidate-manifest.json"), json.writeValueAsString(frozenManifest.fileReport()));
            datasetPreflight = runtimeDatasetPreflight(dataset, articleIds, frozenManifest.semanticPairKeys());
            if ("FAILED".equals(datasetPreflight.get("outcome"))) {
                BenchmarkDispatchFence.stop("DATASET_PREFLIGHT_FAILED");
                mark("dataset-preflight-failed", datasetPreflight);
                stop = new BenchmarkWindow.Outcome(
                        "DATASET_PREFLIGHT_FAILED", null, null, null, POLL.multipliedBy(BenchmarkProgress.QUIET_POLLS));
            } else {
                BenchmarkDispatchFence.freezeAnalysisManifest(frozenManifest.pairChannels());
                var releasedReservations = BenchmarkDispatchFence.releaseUnusedReservations();
                // Freeze and review the union of unique legs from up to sixteen alternatives before weak work
                // opens. The final reread still overlays accepted ordinary decisions on the reviewed graph.
                var reservationAudit = CausalBenchmarkFinalPathAudit.load(db);
                finalPathGraphLoadCount++;
                var preliminaryPairRows = pairs(dataset, articleIds, reservationAudit);
                var reservationBatch = CausalBenchmarkFinalPathAudit.reservationReviewBatch(preliminaryPairRows);
                var maximumReservedCalls = reservationBatch.required() ? remainingCallCapacity(paidLimits) : 0;
                var finalPathCapacityBlock = finalPathCapacityBlock(reservationBatch.required(), paidLimits);
                if (finalPathCapacityBlock != null) {
                    finalPathFlowDecision = CausalBenchmarkRunGovernor.decide(
                            finalPathCapacityBlock,
                            BenchmarkDispatchFence.snapshot().stopReason(),
                            runSpendUsd(usageBefore, null),
                            maxUsd);
                    finalPathAudit = reservationAudit;
                    pairRows = preliminaryPairRows;
                    finalPathReview = new CausalBenchmarkFinalPathReviewExecutor.Execution(
                            reservationBatch,
                            "NOT_EXECUTED_INSUFFICIENT_RESERVED_CAPACITY",
                            finalPathCapacityBlock,
                            List.of(),
                            List.of(),
                            List.of());
                    BenchmarkDispatchFence.stop(finalPathFlowDecision.terminalReason());
                    stop = new BenchmarkWindow.Outcome(
                            finalPathCapacityBlock, null, null, null, POLL.multipliedBy(BenchmarkProgress.QUIET_POLLS));
                } else {
                    var reservationKey = reservationBatch.fingerprint();
                    if (reservationBatch.required()) {
                        BenchmarkDispatchFence.reserveFinalReviewCapacity(reservationKey, maximumReservedCalls);
                    }
                    var priorityRun =
                            executeFinalPathReviews(outDir, dataset, articleIds, reservationAudit, usageBefore, maxUsd);
                    finalPathAudit = priorityRun.audit();
                    finalPathReview = priorityRun.execution();
                    finalPathReviewRounds = priorityRun.roundReports();
                    pairRows = priorityRun.pairRows();
                    var releasedFinalCalls = reservationBatch.required()
                            ? BenchmarkDispatchFence.releaseFinalReviewCapacity(reservationKey)
                            : 0;
                    finalPathFlowDecision = CausalBenchmarkRunGovernor.decide(
                            priorityRun.stopReason(),
                            BenchmarkDispatchFence.snapshot().stopReason(),
                            runSpendUsd(usageBefore, null),
                            maxUsd);
                    mark(
                            "final-path-review",
                            Map.of(
                                    "execution",
                                    finalPathReview.execution(),
                                    "rounds",
                                    finalPathReviewRounds.size(),
                                    "completedLegs",
                                    finalPathReview.results().stream()
                                            .filter(row -> "COMPLETED".equals(row.status()))
                                            .count(),
                                    "confirmedLegs",
                                    finalPathReview.reviewedLegs().stream()
                                            .filter(CausalBenchmarkFinalPathAudit.ReviewedLeg::confirmed)
                                            .count(),
                                    "maximumReservedCalls",
                                    maximumReservedCalls,
                                    "releasedFinalCalls",
                                    releasedFinalCalls));
                    if (finalPathFlowDecision.stopRun()) {
                        if (BenchmarkDispatchFence.snapshot().stopReason() == null) {
                            BenchmarkDispatchFence.stop(finalPathFlowDecision.terminalReason());
                        }
                        stop = new BenchmarkWindow.Outcome(
                                finalPathFlowDecision.terminalReason(),
                                null,
                                null,
                                null,
                                POLL.multipliedBy(BenchmarkProgress.QUIET_POLLS));
                    } else {
                        BenchmarkDispatchFence.openPaidAnalysisOnly();
                        mark(
                                "analysis-open-review-fenced",
                                Map.of(
                                        "candidateManifest",
                                        frozenManifest.hash(),
                                        "pairs",
                                        frozenManifest.pairKeys().size(),
                                        "releasedReservations",
                                        releasedReservations,
                                        "reservedFinalReviewCalls",
                                        maximumReservedCalls));
                        var admissionReady = awaitAdmissionPreview(articleIds, usageBefore, maxUsd);
                        if (!"ADMISSION_READY".equals(admissionReady.reason())) {
                            stop = admissionReady;
                        } else {
                            admissionPreflight = CausalBenchmarkReviewAdmissionPreflight.read(db, startedAt);
                            mark("review-admission-preflight", admissionPreflight);
                            if ("FAILED".equals(admissionPreflight.get("outcome"))) {
                                BenchmarkDispatchFence.stop("ADMISSION_PREFLIGHT_FAILED");
                                stop = new BenchmarkWindow.Outcome(
                                        "ADMISSION_PREFLIGHT_FAILED",
                                        null,
                                        null,
                                        null,
                                        POLL.multipliedBy(BenchmarkProgress.QUIET_POLLS));
                            } else {
                                BenchmarkDispatchFence.openPaidReview();
                                mark(
                                        "review-open",
                                        Map.of("admissionPreflight", CausalBenchmarkReviewAdmissionPreflight.VERSION));
                                stop = awaitIdle(articleIds, usageBefore, maxUsd);
                            }
                        }
                        BenchmarkDispatchFence.pausePaidAnalysis();
                    }
                    // This is the single final reread. It includes accepted ordinary decisions even when the
                    // bounded ordinary queue stopped on TIMEOUT instead of reaching global IDLE.
                    finalPathAudit =
                            CausalBenchmarkFinalPathAudit.load(db).withReviewedLegs(finalPathReview.reviewedLegs());
                    finalPathGraphLoadCount++;
                    pairRows = pairs(dataset, articleIds, finalPathAudit);
                    savedMediatedPaths = CausalBenchmarkMediatedPathRecorder.schedule(
                            pairRows, causalPaths, pathAdapters, mediatedPaths, Instant.now());
                    mark(
                            "final-path-finalized",
                            Map.of(
                                    "analysisStopReason",
                                    stop.reason(),
                                    "savedMediatedPaths",
                                    savedMediatedPaths.size()));
                }
            }
        } else {
            BenchmarkDispatchFence.stop(preparation.reason());
            stop = new BenchmarkWindow.Outcome(
                    preparation.reason(), null, null, null, POLL.multipliedBy(BenchmarkProgress.QUIET_POLLS));
        }
        if (finalPathAudit == null) {
            finalPathAudit = CausalBenchmarkFinalPathAudit.load(db);
            finalPathGraphLoadCount++;
            pairRows = pairs(dataset, articleIds, finalPathAudit);
            var finalPathBatch = CausalBenchmarkFinalPathAudit.pendingReviewBatch(pairRows);
            finalPathReview = new CausalBenchmarkFinalPathReviewExecutor.Execution(
                    finalPathBatch,
                    finalPathBatch.required() ? "NOT_EXECUTED_PREPARATION_NOT_READY" : "NOT_REQUIRED",
                    finalPathBatch.required() ? stop.reason() : null,
                    List.of(),
                    List.of(),
                    List.of());
        }
        var terminalReason = stop.reason();
        // No worker may start another paid call after the terminal observation. The final report
        // therefore describes a genuinely closed fence even when the run ended normally at IDLE.
        BenchmarkDispatchFence.close();
        var usageAfter = usage("RUN_FINISH");
        var finishedAt = Instant.now();
        mark("stopped", Map.of("reason", terminalReason, "usageAfter", String.valueOf(usageAfter)));

        var result = new LinkedHashMap<String, Object>();
        result.put("benchmark", dataset.path("version").asString());
        result.put("benchmarkScope", scope.name());
        result.put("sourceDatasetSha256", sourceDatasetSha256);
        if (dataset.path("diagnosticProfile").isObject()) {
            result.put("datasetProfile", dataset.path("diagnosticProfile").deepCopy());
        }
        result.put("providerMode", BenchmarkProviderMode.LIVE_OPENROUTER.name());
        result.put("sleepInhibition", sleepInhibitor.report());
        result.put("providerUsageGuard", providerUsageGuard.report());
        result.put("runManifest", runManifest);
        if (!rel143Freeze.isEmpty()) result.put("rel143Freeze", rel143Freeze);
        result.put("runId", outDir.getFileName().toString());
        result.put("synthetic", true);
        result.put("startedAt", startedAt.toString());
        result.put("inputClosedAt", inputClosedAt.toString());
        result.put("finishedAt", finishedAt.toString());
        result.put("stopReason", terminalReason);
        putObservation(result, stop);
        result.put("backlog", backlog());
        result.put("phases", preparation.report());
        result.put("datasetPreflight", datasetPreflight);
        result.put("reviewAdmissionPreflight", admissionPreflight);
        var finalManifest = candidateManifest();
        var manifestStable = frozenManifest != null && frozenManifest.hash().equals(finalManifest.hash());
        result.put("candidateManifest", candidateManifestReport(frozenManifest, finalManifest, manifestStable));
        // REL-41: which configuration variant this run measured.
        var variant = new LinkedHashMap<String, Object>();
        for (var key : List.of(
                "chainnews.candidates.provisional-anchors-enabled",
                "chainnews.candidates.max-provisional-anchors",
                "chainnews.candidates.config-generation",
                "chainnews.candidates.entity-policy-version",
                "chainnews.candidates.hub-fan-out",
                "chainnews.candidates.implied-claims-enabled",
                "chainnews.events.entity-resolution.algorithm-version",
                "chainnews.events.extraction.propositions-v2-enabled",
                "chainnews.events.time.temporal-evidence-v2-enabled",
                "chainnews.candidates.proposition-v2-enabled",
                "chainnews.candidates.unknown-time-source-quota",
                "chainnews.candidates.impact-exposure-enabled",
                "chainnews.candidates.impact-exposure-quota",
                "chainnews.causality.final-verdict-v2-enabled",
                "chainnews.validation.final-verdict-v2-enabled",
                "chainnews.validation.revision-v2-enabled",
                "chainnews.validation.mediated-paths-enabled")) {
            variant.put(key, environment.getProperty(key));
        }
        result.put("variant", variant);
        result.put("models", extractionModels());
        result.put("paidLimits", paidLimits.report());
        result.put("paidDispatch", dispatchReport());
        result.put("offlineGate", offlineGate);
        if (diagnosticGate != null) result.put("diagnosticGate", diagnosticGate);
        result.put("extractionPreflight", preflight);
        result.put("openRouterUsdSpent", usageBefore == null || usageAfter == null ? null : usageAfter - usageBefore);
        var articleRows = articles(dataset, articleIds);
        result.put("articles", articleRows);
        result.put("extractionFailures", extractionFailures(articleRows));
        result.put("pairs", pairRows);
        result.put("finalPathReviewBatch", finalPathReview.report());
        result.put("finalPathFlowDecision", finalPathFlowDecision.report());
        result.put("finalPathReviewRounds", finalPathReviewRounds);
        result.put("finalPathGraphLoadCount", finalPathGraphLoadCount);
        result.put("savedMediatedPaths", savedMediatedPaths);
        result.put("causalPathMetrics", CausalPathContractMetrics.read(db));
        var acceptedAudit = acceptedRelationAudit(dataset, articleIds);
        var unexpectedAccepted = acceptedAudit.unexpected();
        var incidentalAccepted = acceptedAudit.incidental();
        var classifiedAccepted = CausalBenchmarkUnexpectedAcceptedClassifier.classify(
                acceptedAudit, pairRows, this::hasGroundedAuxiliaryEvidence);
        var unexpectedAcceptedAudit = classifiedAccepted.report();
        Files.writeString(
                outDir.resolve("unexpected-accepted-audit.json"), json.writeValueAsString(unexpectedAcceptedAudit));
        var relationIds = db.sql("SELECT relation_id::text FROM event_relations")
                .query(String.class)
                .list();
        var storedAccepts =
                count("SELECT count(*) FROM causal_decisions WHERE authority = 'LLM' AND outcome = 'ACCEPT'");
        var graphReport = graph();
        var edges = graphReport.get("causalEdges");
        var suppressed = relationIds.isEmpty() ? storedAccepts : 0;
        var technical = technicalCompletion();
        result.put("technicalCompletion", technical);
        var shadowScoringInputs = new LinkedHashMap<String, Object>();
        shadowScoringInputs.put("storedAccepts", storedAccepts);
        shadowScoringInputs.put("shadowSuppressedAccepts", suppressed);
        shadowScoringInputs.put("activePostgreSqlRelations", relationIds.size());
        shadowScoringInputs.put("activeNeo4jEdges", edges instanceof Number number ? number.longValue() : 0);
        shadowScoringInputs.put("offendingRelationIds", relationIds);
        var scoringInputs = new LinkedHashMap<String, Object>();
        scoringInputs.put("shadow", shadowScoringInputs);
        scoringInputs.put("acceptedRelationAudit", unexpectedAcceptedAudit);
        scoringInputs.put("candidateManifestStable", manifestStable);
        scoringInputs.put("technicalCompletion", technical);
        result.put("scoringInputs", scoringInputs);
        result.put("unexpectedAccepted", unexpectedAccepted);
        result.put("incidentalAccepted", incidentalAccepted);
        result.put("unexpectedAcceptedAudit", unexpectedAcceptedAudit);
        result.put("hypotheses", hypotheses(dataset, articleIds));
        result.put("candidatePairs", diagnostic(() -> streamPairs(benchmarkEventTopics(articleIds))));
        result.put(
                "eventFacts",
                db.sql("""
                SELECT f.event_id::text AS id, f.canonical_type AS type, f.raw_type_label,
                       f.classification_state, f.classification_version, f.identity_status AS identity,
                       f.lifecycle_status AS lifecycle, f.time_start::text AS start,
                       (SELECT coalesce(json_agg(json_build_object('name', e.canonical_name, 'entityType', e.entity_type,
                               'role', c.entity_role, 'provisional', c.provisional) ORDER BY e.canonical_name), '[]')::text
                        FROM candidate_event_entities c LEFT JOIN entities e ON e.id = c.entity_id
                        WHERE c.event_id = f.event_id AND c.event_facts_version = f.event_facts_version) AS entities
                FROM candidate_event_facts f
                """)
                        .query((rs, n) -> {
                            var row = new LinkedHashMap<String, Object>();
                            row.put("eventId", rs.getString("id"));
                            row.put("type", rs.getString("type"));
                            row.put("rawTypeLabel", rs.getString("raw_type_label"));
                            row.put("classificationState", rs.getString("classification_state"));
                            row.put("classificationVersion", rs.getLong("classification_version"));
                            row.put("identity", rs.getString("identity"));
                            row.put("lifecycle", rs.getString("lifecycle"));
                            row.put("timeStart", rs.getString("start"));
                            row.put("entities", json.readTree(rs.getString("entities")));
                            return (Map<String, Object>) row;
                        })
                        .list());
        result.put(
                "claimLinks",
                db.sql("""
                SELECT cause_event_id::text AS c, effect_event_id::text AS e, status, strongest_kind, publisher_count
                FROM event_relation_claim_links
                """)
                        .query((rs, n) -> Map.<String, Object>of(
                                "cause",
                                rs.getString("c"),
                                "effect",
                                rs.getString("e"),
                                "status",
                                rs.getString("status"),
                                "strongestKind",
                                String.valueOf(rs.getString("strongest_kind")),
                                "publishers",
                                rs.getInt("publisher_count")))
                        .list());
        result.put("stageCounts", stageCounts());
        result.put("entitySummary", diagnostic(this::entitySummary));
        result.put(
                "selectedByReason",
                diagnostic(() -> db.sql("""
                SELECT code, count(*) AS n FROM (
                    SELECT DISTINCT ON (r.source_event_id, r.target_event_id) r.reason_codes
                    FROM candidate_selection_results r
                    JOIN causal_candidates c ON c.source_event_id = r.source_event_id
                                            AND c.target_event_id = r.target_event_id AND c.status = 'ACTIVE'
                    WHERE r.selection_status = 'SELECTED'
                    ORDER BY r.source_event_id, r.target_event_id, r.created_at DESC
                ) latest, jsonb_array_elements_text(latest.reason_codes) code
                GROUP BY code ORDER BY code
                """)
                        .query((rs, n) -> rs.getString("code") + "=" + rs.getLong("n"))
                        .list()));
        result.put("decisionsByChannel", diagnostic(this::decisionsByChannel));
        result.put(
                "analysisReasons",
                diagnostic(() -> db.sql("""
                SELECT reason || '=' || count(*) FROM (
                    SELECT coalesce(reanalysis_reason, 'BEFORE_V54') AS reason FROM causal_analysis_results) reasons
                GROUP BY reason ORDER BY reason
                """).query(String.class).list()));
        result.put("executionLineage", diagnostic(() -> CausalExecutionLineage.read(db)));
        result.put("httpAttemptFormula", diagnostic(() -> CausalHttpAttemptFormula.read(db, 1, 1, 1)));
        result.put("tokens", tokens());
        var cost = benchmarkCost(
                usageBefore, usageAfter, List.copyOf(articleIds.values()), finalPathReview, startedAt, finishedAt);
        result.put("cost", cost);
        result.put("stageUsage", stageUsage(result.get("openRouterUsdSpent")));
        result.put("semanticOffline", semanticOffline(dataset, articleIds));
        result.put("exhaustiveCoverage", exhaustiveCoverage(dataset, articleIds));
        result.put("graph", graphReport);
        result.put("timeline", timeline);
        var rawResult = CausalBenchmarkCrashSafeReport.pending(result, "raw-results.json");
        CausalBenchmarkCrashSafeReport.write(json, outDir.resolve("raw-results.json"), rawResult);
        Map<String, Object> finalResult;
        try {
            finalResult = CausalBenchmarkCrashSafeReport.score(dataset, rawResult);
        } catch (RuntimeException scoringFailure) {
            var failedResult = CausalBenchmarkCrashSafeReport.failed(rawResult, scoringFailure);
            try {
                CausalBenchmarkCrashSafeReport.write(json, outDir.resolve("results.json"), failedResult);
            } catch (IOException writeFailure) {
                scoringFailure.addSuppressed(writeFailure);
            }
            throw scoringFailure;
        }
        CausalBenchmarkCrashSafeReport.write(json, outDir.resolve("results.json"), finalResult);
        System.out.println(
                "BENCHMARK RESULTS: " + outDir.resolve("results.json").toAbsolutePath());
    }

    /**
     * Resumes only the durable final-path checkpoint. It deliberately skips extraction, discovery and the weak
     * candidate queue, so a process restart cannot force already paid adjacent-leg responses to be bought again.
     */
    private void resumeFinalPathOnly(
            Path sourceCheckpoint,
            Path outDir,
            JsonNode dataset,
            BenchmarkScope scope,
            String sourceDatasetSha256,
            Map<String, Object> runManifest,
            PaidLimits paidLimits,
            Map<String, Object> offlineGate,
            Map<String, Object> diagnosticGate,
            Instant startedAt,
            Double usageBefore)
            throws IOException {
        var source = sourceCheckpoint.toAbsolutePath().normalize();
        if (!Files.isRegularFile(source)) {
            throw new IllegalArgumentException("final-path resume checkpoint is not a regular file: " + source);
        }
        var checkpoint = outDir.resolve("final-path-leg-reviews.json");
        Files.copy(source, checkpoint, StandardCopyOption.REPLACE_EXISTING);
        var journal = new CausalBenchmarkFinalPathReviewExecutor.FileJournal(checkpoint, json);
        var executor = new CausalBenchmarkFinalPathReviewExecutor(
                leg -> {
                    throw new CausalBenchmarkFinalPathReviewExecutor.ReviewHalted(
                            "FINAL_PATH_CHECKPOINT_DOSSIER_MISSING");
                },
                finalPathRoleReviewer(),
                finalPathDispatchGate(usageBefore, paidLimits.dispatchStopUsd()),
                journal,
                json,
                true);
        var prepared = executor.prepareFromJournal();
        var capacityBlock = finalPathCapacityBlock(prepared.batch().required(), paidLimits);
        CausalBenchmarkFinalPathReviewExecutor.Execution execution;
        if (capacityBlock != null) {
            execution = new CausalBenchmarkFinalPathReviewExecutor.Execution(
                    prepared.batch(),
                    "NOT_EXECUTED_INSUFFICIENT_RESERVED_CAPACITY",
                    capacityBlock,
                    prepared.results(),
                    List.of(),
                    prepared.calls());
            journal.save(execution.report());
            BenchmarkDispatchFence.stop(capacityBlock);
        } else {
            if (prepared.batch().required()) {
                BenchmarkDispatchFence.reserveFinalReviewCapacity(
                        prepared.batch().fingerprint(), remainingCallCapacity(paidLimits));
            }
            execution = executor.execute(prepared);
            if (prepared.batch().required()) {
                BenchmarkDispatchFence.releaseFinalReviewCapacity(
                        prepared.batch().fingerprint());
            }
        }
        BenchmarkDispatchFence.close();
        var usageAfter = usage("FINAL_PATH_RESUME_FINISH");
        var finishedAt = Instant.now();
        var newCallCount =
                Math.max(0, execution.calls().size() - prepared.calls().size());
        var newCalls = execution
                .calls()
                .subList(
                        execution.calls().size() - newCallCount,
                        execution.calls().size());
        var newExecution = new CausalBenchmarkFinalPathReviewExecutor.Execution(
                execution.batch(),
                execution.execution(),
                execution.stopReason(),
                execution.results(),
                execution.reviewedLegs(),
                newCalls);
        var result = new LinkedHashMap<String, Object>();
        result.put("benchmark", dataset.path("version").asString());
        result.put("benchmarkScope", scope.name());
        result.put("sourceDatasetSha256", sourceDatasetSha256);
        result.put("providerMode", BenchmarkProviderMode.LIVE_OPENROUTER.name());
        result.put("mode", "FINAL_PATH_RESUME_ONLY");
        result.put("sleepInhibition", sleepInhibitor.report());
        result.put("providerUsageGuard", providerUsageGuard.report());
        result.put("runManifest", runManifest);
        result.put("startedAt", startedAt.toString());
        result.put("finishedAt", finishedAt.toString());
        result.put("stopReason", execution.stopReason() == null ? execution.execution() : execution.stopReason());
        result.put("resumeSource", source.toString());
        result.put("checkpointProviderCalls", prepared.calls().size());
        result.put("newProviderCalls", newCallCount);
        result.put("maximumRemainingCallsAtStart", prepared.maximumRemainingCalls());
        result.put("paidLimits", paidLimits.report());
        result.put("paidDispatch", dispatchReport());
        result.put("offlineGate", offlineGate);
        if (diagnosticGate != null) result.put("diagnosticGate", diagnosticGate);
        result.put("openRouterUsdSpent", usageBefore == null || usageAfter == null ? null : usageAfter - usageBefore);
        result.put("finalPathReviewBatch", execution.report());
        result.put("cost", benchmarkCost(usageBefore, usageAfter, List.of(), newExecution, startedAt, finishedAt));
        result.put("timeline", timeline);
        Files.writeString(outDir.resolve("results.json"), json.writeValueAsString(result));
        System.out.println(
                "BENCHMARK RESULTS: " + outDir.resolve("results.json").toAbsolutePath());
    }

    // ---- real news stream (Google News RSS) ----------------------------------------------------------------

    /**
     * Real-stream mode: {@code CHAINNEWS_BENCHMARK_QUERIES="label=query;label=query"} pulls each query from Google
     * News RSS (cap {@code CHAINNEWS_GOOGLE_NEWS_MAX_ARTICLES_PER_RUN}), runs the pipeline and reports per topic how
     * entities were resolved or created and which candidate pairs were found. No gold labels.
     */
    private void newsStream(String queries) throws Exception {
        var outDir = Path.of(env("CHAINNEWS_BENCHMARK_DIR", "../reporting test"))
                .resolve("stream-"
                        + DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
                                .withZone(ZoneOffset.UTC)
                                .format(Instant.now()));
        Files.createDirectories(outDir);
        var paidLimits = paidLimits();
        BenchmarkDispatchFence.configure(paidLimits.fenceLimits());
        var maxUsd = paidLimits.dispatchStopUsd();
        frozenPrices = frozenPrices();
        if (Boolean.parseBoolean(env("CHAINNEWS_BENCHMARK_REQUIRE_FROZEN_PRICES", "true"))) {
            BenchmarkCost.requirePrices(frozenPrices, expectedPriceKeys());
        }
        providerUsageGuard = providerUsageGuard(paidLimits);
        var startedAt = Instant.now();
        var initialUsage = usageCheck("NEWS_STREAM_START");
        if (initialUsage.unavailableUnsafe()) {
            throw new IllegalStateException("provider usage and locally priced observed usage are unavailable; "
                    + "the USD limit cannot be enforced");
        }
        var usageBefore = initialUsage.usageUsd();
        mark("start", Map.of("usageBefore", String.valueOf(usageBefore), "limits", paidLimits.report()));

        var reportOnly = Boolean.parseBoolean(env("CHAINNEWS_BENCHMARK_REPORT_ONLY", "false"));
        var topics = new LinkedHashMap<String, Map<String, Object>>();
        var articleIds = new LinkedHashMap<String, UUID>();
        for (var item : queries.split(";")) {
            var parts = item.split("=", 2);
            var label = parts[0].strip();
            var query = parts.length > 1 ? parts[1].strip() : label;
            // Report-only: the pipeline already ran (e.g. the real app on the e2e stand); report its latest run.
            var fetched = reportOnly
                    ? null
                    : fetchNews.execute(env("CHAINNEWS_BENCHMARK_SOURCE", "google-news"), NewsQuery.us(query));
            var runId = db.sql("SELECT id FROM ingestion_runs WHERE query = :q ORDER BY started_at DESC LIMIT 1")
                    .param("q", query)
                    .query(UUID.class)
                    .optional()
                    .orElse(null);
            var ids = runId == null
                    ? List.<UUID>of()
                    : db.sql("""
                    SELECT DISTINCT article_id FROM article_deliveries
                    WHERE ingestion_run_id = :run AND article_id IS NOT NULL
                    """).param("run", runId).query(UUID.class).list();
            var topic = new LinkedHashMap<String, Object>();
            topic.put("query", query);
            topic.put(
                    "fetch",
                    fetched == null
                            ? "report-only"
                            : Map.of(
                                    "discovered",
                                    fetched.discovered(),
                                    "stored",
                                    fetched.stored(),
                                    "duplicates",
                                    fetched.duplicates(),
                                    "failed",
                                    fetched.failed()));
            topic.put("articleIds", ids);
            topics.put(label, topic);
            for (var id : ids) articleIds.putIfAbsent(label + ":" + id, id);
            mark("ingested", Map.of("topic", label, "articles", ids.size()));
        }

        BenchmarkWindow.Outcome stop = null;
        var inputClosedAt = Instant.now();
        var stopReason = reportOnly ? "REPORT_ONLY" : articleIds.isEmpty() ? "NO_ARTICLES" : null;
        if (stopReason == null) {
            stop = awaitIdle(articleIds, usageBefore, maxUsd);
            stopReason = stop.reason();
        }
        var usageAfter = usage("NEWS_STREAM_FINISH");
        mark("stopped", Map.of("reason", stopReason, "usageAfter", String.valueOf(usageAfter)));

        var result = new LinkedHashMap<String, Object>();
        result.put("benchmark", "news-stream");
        result.put("providerMode", BenchmarkProviderMode.LIVE_OPENROUTER.name());
        result.put("sleepInhibition", sleepInhibitor.report());
        result.put("providerUsageGuard", providerUsageGuard.report());
        result.put("synthetic", false);
        result.put("startedAt", startedAt.toString());
        result.put("inputClosedAt", inputClosedAt.toString());
        result.put("finishedAt", Instant.now().toString());
        result.put("stopReason", stopReason);
        result.put("paidLimits", paidLimits.report());
        result.put("paidDispatch", dispatchReport());
        if (stop != null) putObservation(result, stop);
        result.put("backlog", backlog());
        result.put("causalityEnabled", environment.getProperty("chainnews.causality.enabled"));
        result.put("openRouterUsdSpent", usageBefore == null || usageAfter == null ? null : usageAfter - usageBefore);
        for (var entry : topics.entrySet()) {
            @SuppressWarnings("unchecked")
            var ids = (List<UUID>) entry.getValue().remove("articleIds");
            entry.getValue().putAll(diagnosticMap(() -> topicReport(ids)));
        }
        result.put("topics", topics);
        result.put("crossTopicPairs", diagnostic(() -> crossTopicPairs(topics.keySet(), articleIds)));
        var eventTopics = eventTopics(articleIds);
        result.put("pairs", diagnostic(() -> streamPairs(eventTopics)));
        result.put("crossTopicDiagnostics", diagnostic(() -> crossTopicDiagnostics(eventTopics)));
        result.put("searchFunnel", diagnostic(() -> searchFunnel(eventTopics.keySet())));
        result.put("stageCounts", stageCounts());
        result.put("entitySummary", diagnostic(this::entitySummary));
        result.put(
                "selectedByReason",
                diagnostic(() -> db.sql("""
                SELECT code, count(*) AS n FROM (
                    SELECT DISTINCT ON (r.source_event_id, r.target_event_id) r.reason_codes
                    FROM candidate_selection_results r
                    JOIN causal_candidates c ON c.source_event_id = r.source_event_id
                                            AND c.target_event_id = r.target_event_id AND c.status = 'ACTIVE'
                    WHERE r.selection_status = 'SELECTED'
                    ORDER BY r.source_event_id, r.target_event_id, r.created_at DESC
                ) latest, jsonb_array_elements_text(latest.reason_codes) code
                GROUP BY code ORDER BY code
                """)
                        .query((rs, n) -> rs.getString("code") + "=" + rs.getLong("n"))
                        .list()));
        result.put("decisionsByChannel", diagnostic(this::decisionsByChannel));
        result.put(
                "analysisReasons",
                diagnostic(() -> db.sql("""
                SELECT reason || '=' || count(*) FROM (
                    SELECT coalesce(reanalysis_reason, 'BEFORE_V54') AS reason FROM causal_analysis_results) reasons
                GROUP BY reason ORDER BY reason
                """).query(String.class).list()));
        result.put("stageUsage", stageUsage(result.get("openRouterUsdSpent")));
        result.put("timeline", timeline);
        Files.writeString(outDir.resolve("results.json"), json.writeValueAsString(result));
        System.out.println(
                "BENCHMARK RESULTS: " + outDir.resolve("results.json").toAbsolutePath());
    }

    private static Map<String, Object> diagnosticMap(Supplier<Map<String, Object>> supplier) {
        try {
            return supplier.get();
        } catch (RuntimeException exception) {
            return Map.of("diagnosticError", String.valueOf(exception.getMessage()));
        }
    }

    /** Per topic: articles, extraction, events, how mention entities were resolved, new entities, candidate pairs. */
    private Map<String, Object> topicReport(List<UUID> articleIds) {
        var report = new LinkedHashMap<String, Object>();
        if (articleIds.isEmpty()) {
            report.put("articles", 0);
            return report;
        }
        report.put("articles", articleIds.size());
        report.put(
                "articlesWithContent",
                db.sql("""
                SELECT count(*) FROM articles WHERE id IN (:ids) AND length(coalesce(content, '')) >= 500
                """).param("ids", articleIds).query(Long.class).single());
        report.put(
                "publishers",
                db.sql("SELECT count(DISTINCT publisher) FROM articles WHERE id IN (:ids)")
                        .param("ids", articleIds)
                        .query(Long.class)
                        .single());
        report.put(
                "extractionRuns",
                db.sql("""
                SELECT count(*) FROM event_extraction_runs WHERE article_id IN (:ids)
                """).param("ids", articleIds).query(Long.class).single());
        report.put(
                "mentions",
                db.sql("""
                SELECT count(*) FROM event_mentions m JOIN event_extraction_runs r ON r.id = m.extraction_run_id
                WHERE r.article_id IN (:ids)
                """).param("ids", articleIds).query(Long.class).single());
        report.put(
                "events", db.sql("""
                SELECT count(DISTINCT a.event_id) FROM event_mention_assignments a
                JOIN event_mentions m ON m.id = a.mention_id
                JOIN event_extraction_runs r ON r.id = m.extraction_run_id
                WHERE a.active AND r.article_id IN (:ids)
                """).param("ids", articleIds).query(Long.class).single());
        var resolutions = """
                FROM mention_entity_resolutions res
                JOIN mention_entity_resolution_runs rr ON rr.id = res.run_id
                JOIN event_mentions m ON m.id = rr.mention_id
                JOIN event_extraction_runs r ON r.id = m.extraction_run_id
                WHERE r.article_id IN (:ids)
                """;
        report.put(
                "resolutionsByMethod",
                db.sql("SELECT res.status || '/' || coalesce(res.method, '-') AS k, count(*) AS n " + resolutions
                                + " GROUP BY 1 ORDER BY 2 DESC")
                        .param("ids", articleIds)
                        .query((rs, n) -> rs.getString("k") + "=" + rs.getLong("n"))
                        .list());
        report.put(
                "resolvedCatalogEntities",
                db.sql(
                                "SELECT e.entity_type || ':' || e.canonical_name || '=' || count(*) "
                                        + resolutions.replace(
                                                "WHERE", "JOIN entities e ON e.id = res.selected_entity_id WHERE")
                                        + " AND res.status = 'RESOLVED' GROUP BY e.entity_type, e.canonical_name ORDER BY count(*) DESC LIMIT 15")
                        .param("ids", articleIds)
                        .query(String.class)
                        .list());
        report.put(
                "newProvisionalEntities",
                db.sql("SELECT count(DISTINCT res.selected_entity_id) " + resolutions
                                + " AND res.status = 'PROVISIONAL'")
                        .param("ids", articleIds)
                        .query(Long.class)
                        .single());
        report.put(
                "topProvisionalEntities",
                db.sql("""
                SELECT e.entity_type || ':' || e.canonical_name || '=' || count(DISTINCT r.article_id)
                       || (CASE WHEN count(DISTINCT a.publisher) > 1 THEN ' (' || count(DISTINCT a.publisher) || ' publishers)' ELSE '' END)
                """
                                + resolutions.replace(
                                        "WHERE",
                                        "JOIN entities e ON e.id = res.selected_entity_id "
                                                + "JOIN articles a ON a.id = r.article_id WHERE")
                                + " AND res.status = 'PROVISIONAL' GROUP BY e.entity_type, e.canonical_name"
                                + " ORDER BY count(DISTINCT r.article_id) DESC, 1 LIMIT 25")
                        .param("ids", articleIds)
                        .query(String.class)
                        .list());
        report.put(
                "legalFormVariantsReused",
                db.sql("SELECT res.source_name || ' -> ' || e.canonical_name "
                                + resolutions.replace("WHERE", "JOIN entities e ON e.id = res.selected_entity_id WHERE")
                                + " AND res.method = 'PROVISIONAL_VARIANT' ORDER BY 1 LIMIT 20")
                        .param("ids", articleIds)
                        .query(String.class)
                        .list());
        report.put(
                "ambiguous",
                db.sql("SELECT res.role || ':' || res.source_name " + resolutions
                                + " AND res.status = 'AMBIGUOUS' ORDER BY 1 LIMIT 20")
                        .param("ids", articleIds)
                        .query(String.class)
                        .list());
        report.put(
                "candidatePairsTouchingTopic",
                db.sql("""
                SELECT count(*) FROM causal_candidates c WHERE c.status = 'ACTIVE' AND EXISTS (
                    SELECT 1 FROM event_mention_assignments a JOIN event_mentions m ON m.id = a.mention_id
                    JOIN event_extraction_runs r ON r.id = m.extraction_run_id
                    WHERE a.active AND r.article_id IN (:ids) AND a.event_id IN (c.source_event_id, c.target_event_id))
                """).param("ids", articleIds).query(Long.class).single());
        return report;
    }

    /** Event id → topics of the articles its active mentions come from. */
    private Map<String, Set<String>> eventTopics(Map<String, UUID> articleIds) {
        var result = new HashMap<String, Set<String>>();
        for (var entry : articleIds.entrySet()) {
            var label = entry.getKey().substring(0, entry.getKey().indexOf(':'));
            db.sql("""
                    SELECT DISTINCT a.event_id::text FROM event_mention_assignments a
                    JOIN event_mentions m ON m.id = a.mention_id JOIN event_extraction_runs r ON r.id = m.extraction_run_id
                    WHERE a.active AND r.article_id = :id
                    """)
                    .param("id", entry.getValue())
                    .query(String.class)
                    .list()
                    .forEach(event ->
                            result.computeIfAbsent(event, k -> new TreeSet<>()).add(label));
        }
        return result;
    }

    /** Event id -> frozen benchmark article ids, including events whose canonical type is unresolved. */
    private Map<String, Set<String>> benchmarkEventTopics(Map<String, UUID> articleIds) {
        var result = new HashMap<String, Set<String>>();
        for (var entry : articleIds.entrySet()) {
            db.sql("""
                    SELECT DISTINCT a.event_id::text FROM event_mention_assignments a
                    JOIN event_mentions m ON m.id = a.mention_id
                    JOIN event_extraction_runs r ON r.id = m.extraction_run_id
                    WHERE a.active AND r.article_id = :id
                    """)
                    .param("id", entry.getValue())
                    .query(String.class)
                    .list()
                    .forEach(event -> result.computeIfAbsent(event, ignored -> new TreeSet<>())
                            .add(entry.getKey()));
        }
        return result;
    }

    /** Every candidate pair with its texts, how it was found, the analysis and the latest decision and reviews. */
    private List<Map<String, Object>> streamPairs(Map<String, Set<String>> eventTopics) {
        return db.sql("""
                SELECT c.candidate_id::text AS id, c.source_event_id::text AS s, c.target_event_id::text AS t, c.status,
                       (SELECT r.reason_codes::text FROM candidate_selection_results r
                        WHERE r.source_event_id = c.source_event_id AND r.target_event_id = c.target_event_id
                          AND r.selection_status = 'SELECTED' ORDER BY r.created_at DESC LIMIT 1) AS reasons,
                       (SELECT a.conclusion FROM causal_analysis_results a WHERE a.candidate_id = c.candidate_id
                        ORDER BY a.completed_at DESC LIMIT 1) AS conclusion,
                       (SELECT left(a.result::text, 600) FROM causal_analysis_results a WHERE a.candidate_id = c.candidate_id
                        ORDER BY a.completed_at DESC LIMIT 1) AS analysis,
                       (SELECT d.outcome || ':' || d.authority FROM causal_decisions d WHERE d.candidate_id = c.candidate_id
                        ORDER BY d.decided_at DESC LIMIT 1) AS decision,
                       (SELECT string_agg(v.model_tier || ':' || v.outcome, ', ' ORDER BY v.reviewed_at)
                        FROM causal_model_reviews v WHERE v.candidate_id = c.candidate_id) AS reviews,
                       (SELECT left(v.result::text, 600) FROM causal_model_reviews v WHERE v.candidate_id = c.candidate_id
                        ORDER BY v.reviewed_at DESC LIMIT 1) AS review
                FROM causal_candidates c ORDER BY c.activated_at
                """)
                .query((rs, n) -> {
                    var row = new LinkedHashMap<String, Object>();
                    var source = rs.getString("s");
                    var target = rs.getString("t");
                    row.put("status", rs.getString("status"));
                    row.put(
                            "topics",
                            eventTopics.getOrDefault(source, Set.of("?")) + " -> "
                                    + eventTopics.getOrDefault(target, Set.of("?")));
                    row.put("cause", eventType(source) + ": " + statement(source));
                    row.put("effect", eventType(target) + ": " + statement(target));
                    row.put("selectedBecause", rs.getString("reasons"));
                    row.put("analysis", rs.getString("conclusion"));
                    row.put("decision", rs.getString("decision"));
                    row.put("reviews", rs.getString("reviews"));
                    row.put("analysisResult", rs.getString("analysis"));
                    row.put("lastReview", rs.getString("review"));
                    return (Map<String, Object>) row;
                })
                .list();
    }

    /**
     * Why events of different topics did not become candidates: the current candidate policy on every ordered
     * cross-topic event pair. {@code NO_SHARED_ENTITY} means type and time allowed the pair, only a shared entity
     * was missing — those are listed with their texts for a human look.
     */
    private Map<String, Object> crossTopicDiagnostics(Map<String, Set<String>> eventTopics) {
        var facts = new LinkedHashMap<String, CandidateEventFacts>();
        eventTopics
                .keySet()
                .forEach(id -> candidateFacts.find(UUID.fromString(id)).ifPresent(f -> facts.put(id, f)));
        var reasons = new TreeMap<String, Long>();
        var noSharedEntity = new ArrayList<Map<String, Object>>();
        var eligible = new ArrayList<Map<String, Object>>();
        for (var source : facts.entrySet()) {
            for (var target : facts.entrySet()) {
                var sourceTopics = eventTopics.get(source.getKey());
                var targetTopics = eventTopics.get(target.getKey());
                if (source.getKey().equals(target.getKey()) || !Collections.disjoint(sourceTopics, targetTopics)) {
                    continue;
                }
                var evaluation = rankingPolicy.evaluate(source.getValue(), target.getValue());
                var reason = evaluation.eligible() ? "ELIGIBLE" : evaluation.reason();
                reasons.merge(reason, 1L, Long::sum);
                if (reason.equals("ELIGIBLE") || reason.equals("NO_SHARED_ENTITY")) {
                    var row = new LinkedHashMap<String, Object>();
                    row.put("topics", sourceTopics + " -> " + targetTopics);
                    row.put("cause", source.getValue().eventType() + ": " + statement(source.getKey()));
                    row.put("effect", target.getValue().eventType() + ": " + statement(target.getKey()));
                    (reason.equals("ELIGIBLE") ? eligible : noSharedEntity).add(row);
                }
            }
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("eventsWithFacts", facts.size());
        result.put("policyVerdicts", reasons);
        result.put("eligibleButNotCandidates", eligible.stream().limit(40).toList());
        result.put("typeAndTimeAllowedNoSharedEntity", noSharedEntity.size());
        result.put("noSharedEntitySample", noSharedEntity.stream().limit(60).toList());
        return result;
    }

    /** Active candidate pairs whose two events come from different topics (shared entities across topics). */
    private Map<String, Long> crossTopicPairs(Collection<String> labels, Map<String, UUID> articleIds) {
        var topicOfEvent = new HashMap<String, Set<String>>();
        for (var entry : articleIds.entrySet()) {
            var label = entry.getKey().substring(0, entry.getKey().indexOf(':'));
            db.sql("""
                    SELECT DISTINCT a.event_id::text FROM event_mention_assignments a
                    JOIN event_mentions m ON m.id = a.mention_id JOIN event_extraction_runs r ON r.id = m.extraction_run_id
                    WHERE a.active AND r.article_id = :id
                    """)
                    .param("id", entry.getValue())
                    .query(String.class)
                    .list()
                    .forEach(event -> topicOfEvent
                            .computeIfAbsent(event, k -> new TreeSet<>())
                            .add(label));
        }
        var counts = new TreeMap<String, Long>();
        db.sql(
                        "SELECT source_event_id::text AS s, target_event_id::text AS t FROM causal_candidates WHERE status = 'ACTIVE'")
                .query((rs, n) -> Map.entry(rs.getString("s"), rs.getString("t")))
                .list()
                .forEach(pair -> {
                    var a = String.join("+", topicOfEvent.getOrDefault(pair.getKey(), Set.of("?")));
                    var b = String.join("+", topicOfEvent.getOrDefault(pair.getValue(), Set.of("?")));
                    counts.merge(a + " -> " + b, 1L, Long::sum);
                });
        return counts;
    }

    // ---- ingestion ---------------------------------------------------------------------------------------

    private Map<String, UUID> ingest(JsonNode dataset) {
        var sourceId = sources.registerAndRequireEnabled(new NewsSourceDefinition(
                "causal-benchmark-" + UUID.randomUUID().toString().substring(0, 8),
                "Causal benchmark (synthetic)",
                NewsSourceType.GOOGLE_NEWS_RSS));
        var runId = runs.start(sourceId, NewsQuery.us("causal benchmark"), UUID.randomUUID());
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
            ids.put(
                    key,
                    db.sql("SELECT id FROM articles WHERE canonical_url = :url")
                            .param("url", url.toString())
                            .query(UUID.class)
                            .single());
        }
        runs.complete(runId, ids.size(), ids.size(), 0, 0);
        return ids;
    }

    // ---- waiting -----------------------------------------------------------------------------------------

    private PreparationOutcome awaitPreparation(Map<String, UUID> articles, Double usageBefore, double maxUsd)
            throws InterruptedException {
        var reached = new ArrayList<Map<String, Object>>();
        var phase = 0;
        String zeroBacklogFingerprint = null;
        var zeroBacklogQuietPolls = 0;
        while (true) {
            var snapshot = preparationSnapshot(articles);
            if (snapshot.failedExtractions() > 0) {
                return new PreparationOutcome(false, "EXTRACTION_FAILED", reached, snapshot.report());
            }
            if (snapshot.failedOpenHydrations() > 0) {
                return new PreparationOutcome(false, "OPEN_HYDRATION_FAILED", reached, snapshot.report());
            }
            if (snapshot.failedImpactSignatures() > 0) {
                return new PreparationOutcome(false, "IMPACT_SIGNATURE_FAILED", reached, snapshot.report());
            }
            if (snapshot.technicalBlockedMentions() > 0) {
                return new PreparationOutcome(false, "RESOLUTION_TECHNICAL_BLOCKED", reached, snapshot.report());
            }
            if (CausalBenchmarkPreparationGate.terminalAccountingInvalid(snapshot.mentionReadiness())) {
                return new PreparationOutcome(false, "RESOLUTION_STATE_INCONSISTENT", reached, snapshot.report());
            }
            var dispatch = BenchmarkDispatchFence.snapshot();
            if (dispatch.stopReason() != null) {
                var decision = CausalBenchmarkRunGovernor.decide(null, dispatch.stopReason(), 0.0, maxUsd);
                return new PreparationOutcome(false, decision.terminalReason(), reached, snapshot.report());
            }
            var nowUsage = usage("PREPARATION");
            var runDecision = runDecision(null, usageBefore, nowUsage, maxUsd);
            if (runDecision.stopRun()) {
                BenchmarkDispatchFence.stop(runDecision.terminalReason());
                return new PreparationOutcome(false, runDecision.terminalReason(), reached, snapshot.report());
            }
            if (phase == 0 && snapshot.extractedArticles() == articles.size()) {
                phase = recordPhase("EXTRACTION", snapshot, reached);
            }
            if (phase == 1 && snapshot.mentions() > 0 && snapshot.currentClassifications() == snapshot.mentions()) {
                phase = recordPhase("CLASSIFICATION", snapshot, reached);
            }
            if (phase == 2
                    && CausalBenchmarkPreparationGate.resolutionReady(
                            snapshot.mentionReadiness(), snapshot.pendingReconciliations())) {
                phase = recordPhase("EMBEDDING_RESOLUTION_RECONCILIATION", snapshot, reached);
            }
            if (phase == 3
                    && CausalBenchmarkPreparationGate.propositionBindingsStalled(
                            snapshot.propositions(),
                            snapshot.currentBindings(),
                            snapshot.pendingOpenHydrations(),
                            snapshot.preparatoryRunnable(),
                            snapshot.preparatoryLeased())) {
                return new PreparationOutcome(false, "PROPOSITION_BINDING_INCOMPLETE", reached, snapshot.report());
            }
            if (phase == 3
                    && snapshot.currentBindings() == snapshot.propositions()
                    && snapshot.pendingOpenHydrations() == 0) {
                phase = recordPhase("PROPOSITION_BINDING_OPEN_HYDRATION", snapshot, reached);
            }
            if (phase == 4 && snapshot.preparatoryRunnable() == 0 && snapshot.preparatoryLeased() == 0) {
                var fingerprint = candidateManifest().hash() + "|" + snapshot.stabilityKey();
                if (fingerprint.equals(zeroBacklogFingerprint)) zeroBacklogQuietPolls++;
                else {
                    zeroBacklogFingerprint = fingerprint;
                    zeroBacklogQuietPolls = 1;
                }
                if (zeroBacklogQuietPolls >= BenchmarkProgress.QUIET_POLLS) {
                    recordPhase("PRE_ANALYSIS_BACKLOG_ZERO", snapshot, reached);
                    return new PreparationOutcome(true, "READY", reached, snapshot.report());
                }
            } else {
                zeroBacklogFingerprint = null;
                zeroBacklogQuietPolls = 0;
            }
            Thread.sleep(POLL.toMillis());
        }
    }

    private int recordPhase(String name, PreparationSnapshot snapshot, List<Map<String, Object>> reached) {
        var row = new LinkedHashMap<String, Object>();
        row.put("phase", name);
        row.put("reachedAt", Instant.now().toString());
        row.put("snapshot", snapshot.report());
        reached.add(Map.copyOf(row));
        mark("phase-ready", Map.of("phase", name, "snapshot", snapshot.report()));
        return reached.size();
    }

    private PreparationSnapshot preparationSnapshot(Map<String, UUID> articles) {
        var ids = List.copyOf(articles.values());
        var activity = BenchmarkActivity.read(db);
        var preparatoryStages = List.of("OUTBOX", "CANDIDATE_REFRESH", "IMPACT_SIGNATURE", "OPEN_HYDRATION");
        var runnable = preparatoryStages.stream()
                .map(activity.stages()::get)
                .filter(Objects::nonNull)
                .mapToLong(BenchmarkActivity.StageSnapshot::runnable)
                .sum();
        var leased = preparatoryStages.stream()
                .map(activity.stages()::get)
                .filter(Objects::nonNull)
                .mapToLong(BenchmarkActivity.StageSnapshot::leased)
                .sum();
        var extracted = db.sql(
                        "SELECT count(DISTINCT article_id) FROM event_extraction_runs WHERE article_id IN (:ids)")
                .param("ids", ids)
                .query(Long.class)
                .single();
        var mentionReadiness = CausalBenchmarkMentionSnapshotReader.read(db, ids);
        var propositions = db.sql("""
                SELECT count(*) FROM event_relation_claims claim
                JOIN event_extraction_runs run ON run.id=claim.extraction_run_id
                WHERE run.article_id IN (:ids) AND claim.contract_version=2
                """).param("ids", ids).query(Long.class).single();
        var bindings = db.sql("""
                SELECT count(DISTINCT binding.proposition_id)
                FROM event_relation_proposition_binding_versions binding
                JOIN event_relation_claims claim ON claim.id=binding.proposition_id
                JOIN event_extraction_runs run ON run.id=claim.extraction_run_id
                WHERE run.article_id IN (:ids) AND binding.current
                """).param("ids", ids).query(Long.class).single();
        return new PreparationSnapshot(
                extracted,
                count("SELECT count(*) FROM articles WHERE processing_state='FAILED'"),
                mentionReadiness,
                count("SELECT count(*) FROM event_reconciliation_operations WHERE status <> 'COMPLETED'"),
                propositions,
                bindings,
                count("SELECT count(*) FROM causal_open_candidate_intake WHERE status='ACTIVE' "
                        + "AND processing_state IN ('AWAITING_ENDPOINT_SNAPSHOT','HYDRATING')"),
                count("SELECT count(*) FROM causal_open_candidate_intake WHERE processing_state='FAILED'"),
                count("SELECT count(*) FROM impact_signature_jobs WHERE status IN ('FAILED','BUDGET_BLOCKED')"),
                runnable,
                leased,
                activity.stages());
    }

    private CandidateManifest candidateManifest() {
        var rows = new ArrayList<Map<String, Object>>();
        db.sql("""
                SELECT c.candidate_id::text AS candidate_id, c.source_event_id::text AS source_id,
                       c.target_event_id::text AS target_id, c.lifecycle_version,
                       c.active_evaluation_fingerprint AS fingerprint,
                       coalesce(selection.origin, 'UNKNOWN') AS origin,
                       coalesce(string_agg(DISTINCT channel.channel, ',' ORDER BY channel.channel), '') AS channels
                FROM causal_candidates c
                LEFT JOIN candidate_selection_results selection
                  ON selection.run_id=c.active_run_id AND selection.source_event_id=c.source_event_id
                 AND selection.target_event_id=c.target_event_id
                 AND selection.evaluation_fingerprint=c.active_evaluation_fingerprint
                LEFT JOIN candidate_discovery_channels channel
                  ON channel.run_id=c.active_run_id AND channel.source_event_id=c.source_event_id
                 AND channel.target_event_id=c.target_event_id AND channel.quota_decision='SELECTED'
                WHERE c.status='ACTIVE'
                GROUP BY c.candidate_id,c.source_event_id,c.target_event_id,c.lifecycle_version,
                         c.active_evaluation_fingerprint,selection.origin
                ORDER BY c.candidate_id
                """)
                .query((row, number) -> {
                    var item = new LinkedHashMap<String, Object>();
                    item.put("key", "candidate:" + row.getString("candidate_id"));
                    item.put("kind", "EVENT_PAIR");
                    item.put("candidateId", row.getString("candidate_id"));
                    item.put("sourceEventId", row.getString("source_id"));
                    item.put("targetEventId", row.getString("target_id"));
                    item.put("semanticPair", row.getString("source_id") + ">" + row.getString("target_id"));
                    item.put("lifecycleVersion", row.getLong("lifecycle_version"));
                    item.put("evaluationFingerprint", row.getString("fingerprint"));
                    item.put("origin", row.getString("origin"));
                    item.put("channels", row.getString("channels"));
                    rows.add(Map.copyOf(item));
                    return item;
                })
                .list();
        db.sql("""
                SELECT DISTINCT work.paid_work_key, work.hypothesis_id::text AS hypothesis_id,
                       intake.candidate_id::text AS candidate_id, version.material_fingerprint,
                       version.initial_origin,
                       CASE WHEN candidate.source_event_id IS NULL
                            THEN 'mention:' || candidate.source_endpoint_id::text
                            ELSE candidate.source_event_id::text END AS source_id,
                       CASE WHEN candidate.target_event_id IS NULL
                            THEN 'mention:' || candidate.target_endpoint_id::text
                            ELSE candidate.target_event_id::text END AS target_id
                FROM causal_open_hypothesis_work work
                JOIN causal_open_hypothesis_current current
                  ON current.hypothesis_id=work.hypothesis_id
                 AND current.hypothesis_version=work.hypothesis_version
                JOIN causal_open_hypothesis_versions version
                  ON version.hypothesis_id=work.hypothesis_id
                 AND version.hypothesis_version=work.hypothesis_version
                JOIN causal_open_candidate_intake intake ON intake.hypothesis_id=work.hypothesis_id
                JOIN candidate_open_hypotheses candidate ON candidate.candidate_id=intake.candidate_id
                WHERE work.action='ANALYZE' AND intake.status='ACTIVE'
                  AND intake.processing_state='REGISTERED'
                ORDER BY work.paid_work_key
                """)
                .query((row, number) -> {
                    var item = new LinkedHashMap<String, Object>();
                    item.put("key", "open:" + row.getString("paid_work_key").strip());
                    item.put("kind", "OPEN_ENDPOINT");
                    item.put("candidateId", row.getString("candidate_id"));
                    item.put("hypothesisId", row.getString("hypothesis_id"));
                    item.put("sourceEndpoint", row.getString("source_id"));
                    item.put("targetEndpoint", row.getString("target_id"));
                    item.put("semanticPair", row.getString("source_id") + ">" + row.getString("target_id"));
                    item.put(
                            "materialFingerprint",
                            row.getString("material_fingerprint").strip());
                    item.put("origin", row.getString("initial_origin"));
                    rows.add(Map.copyOf(item));
                    return item;
                })
                .list();
        rows.sort(Comparator.comparing(row -> String.valueOf(row.get("key"))));
        var eventPairs = rows.stream()
                .filter(row -> "EVENT_PAIR".equals(row.get("kind")))
                .map(row -> new EventPairRequest(
                        UUID.fromString(String.valueOf(row.get("sourceEventId"))),
                        UUID.fromString(String.valueOf(row.get("targetEventId")))))
                .toList();
        var relationClaims = causalContext.findRelationClaims(eventPairs).stream()
                .flatMap(claims -> claims.claims().stream())
                .toList();
        var pairChannels = new LinkedHashMap<String, BenchmarkDispatchFence.PairChannel>();
        var channelRows = rows.stream()
                .map(row -> {
                    var sourceId = "OPEN_ENDPOINT".equals(row.get("kind"))
                            ? null
                            : UUID.fromString(String.valueOf(row.get("sourceEventId")));
                    var targetId = "OPEN_ENDPOINT".equals(row.get("kind"))
                            ? null
                            : UUID.fromString(String.valueOf(row.get("targetEventId")));
                    var channel = "OPEN_ENDPOINT".equals(row.get("kind"))
                            ? BenchmarkDispatchFence.PairChannel.OPEN_ENDPOINT
                            : relationClaims.stream()
                                            .anyMatch(claim -> CausalBenchmarkLiveGate.exactRelationDispatchClaim(
                                                    claim, sourceId, targetId))
                                    ? BenchmarkDispatchFence.PairChannel.PROPOSITION
                                    : BenchmarkDispatchFence.PairChannel.SEARCH;
                    var copy = new LinkedHashMap<>(row);
                    copy.put("dispatchChannel", channel.name());
                    pairChannels.put(String.valueOf(row.get("key")), channel);
                    return (Map<String, Object>) Map.copyOf(copy);
                })
                .toList();
        var frozenRows = List.copyOf(channelRows);
        var pairKeys =
                frozenRows.stream().map(row -> String.valueOf(row.get("key"))).collect(Collectors.toUnmodifiableSet());
        var semanticPairKeys = frozenRows.stream()
                .map(row -> String.valueOf(row.get("semanticPair")))
                .collect(Collectors.toUnmodifiableSet());
        return new CandidateManifest(
                "candidate-manifest-v3-channel-aware",
                sha256(json.writeValueAsString(frozenRows)),
                pairKeys,
                semanticPairKeys,
                Map.copyOf(pairChannels),
                frozenRows);
    }

    private static Map<String, Object> candidateManifestReport(
            CandidateManifest frozen, CandidateManifest current, boolean stable) {
        var row = new LinkedHashMap<String, Object>();
        row.put("version", current.version());
        row.put("frozenHash", frozen == null ? null : frozen.hash());
        row.put("finalHash", current.hash());
        row.put("frozenPairs", frozen == null ? 0 : frozen.pairKeys().size());
        row.put("finalPairs", current.pairKeys().size());
        row.put(
                "frozenSemanticPairs",
                frozen == null ? 0 : frozen.semanticPairKeys().size());
        row.put("finalSemanticPairs", current.semanticPairKeys().size());
        row.put("stable", stable);
        if (frozen != null) {
            var added = new TreeSet<>(current.pairKeys());
            added.removeAll(frozen.pairKeys());
            var removed = new TreeSet<>(frozen.pairKeys());
            removed.removeAll(current.pairKeys());
            row.put("addedKeys", List.copyOf(added));
            row.put("removedKeys", List.copyOf(removed));
        }
        return row;
    }

    private BenchmarkWindow.Outcome awaitIdle(Map<String, UUID> articles, Double usageBefore, double maxUsd)
            throws InterruptedException {
        String previous = null;
        var tracker = new BenchmarkProgress();
        var window = BenchmarkWindow.unbounded(POLL.multipliedBy(BenchmarkProgress.QUIET_POLLS));
        while (true) {
            Thread.sleep(POLL.toMillis());
            var clock = Instant.now();
            var dispatch = BenchmarkDispatchFence.snapshot();
            if (dispatch.stopReason() != null) {
                return window.outcome(CausalBenchmarkRunGovernor.decide(null, dispatch.stopReason(), 0.0, maxUsd)
                        .terminalReason());
            }
            var now = usage("WAIT_IDLE");
            var usdSoFar = runSpendUsd(usageBefore, now);
            var runDecision = CausalBenchmarkRunGovernor.decide(null, null, usdSoFar, maxUsd);
            if (runDecision.stopRun()) {
                BenchmarkDispatchFence.stop(runDecision.terminalReason());
                return window.outcome(runDecision.terminalReason());
            }
            var activity = BenchmarkActivity.read(db);
            var pending = activity.runnable();
            // Review capacity reserved for an analysed pair is unfinished paid work. Counting it in the idle
            // fence prevents a leaked reservation from being reported as a successful IDLE drain.
            var reservedReviews = dispatch.reservedReviewCalls();
            var leased = activity.leased() + reservedReviews;
            var unextracted = db.sql("""
                    SELECT count(*) FROM articles a WHERE a.id IN (:ids)
                      AND NOT EXISTS (SELECT 1 FROM event_extraction_runs r WHERE r.article_id = a.id)
                    """)
                    .param("ids", articles.values())
                    .query(Long.class)
                    .single();
            var failedExtractions = db.sql("""
                    SELECT count(*) FROM articles
                    WHERE id IN (:ids) AND processing_state = 'FAILED'
                    """)
                    .param("ids", articles.values())
                    .query(Long.class)
                    .single();
            if (failedExtractions > 0) {
                mark(
                        "extraction-failed",
                        Map.of(
                                "failed", failedExtractions,
                                "unextracted", unextracted));
                return window.outcome("EXTRACTION_FAILED");
            }
            var progress = String.join(
                    "/",
                    String.valueOf(count("SELECT count(*) FROM event_mentions")),
                    String.valueOf(count("SELECT count(*) FROM event_mention_assignments")),
                    String.valueOf(count("SELECT count(*) FROM causal_candidates")),
                    String.valueOf(count("SELECT count(*) FROM causal_analysis_results")),
                    String.valueOf(count("SELECT count(*) FROM causal_decisions")),
                    String.valueOf(count("SELECT count(*) FROM causal_model_reviews")));
            // Queue fan-out may grow or reshuffle backlog while useful work completes. Conversely, repeated
            // invalidation may change queue counters without completing anything. Stall detection therefore
            // follows persisted material completions, while pending/leased remain the idle safety condition.
            var snapshot = activity.progress() + "/" + progress;
            var changed = previous == null || !snapshot.equals(previous);
            if (changed)
                mark(
                        "progress",
                        Map.of(
                                "pending",
                                pending,
                                "leased",
                                leased,
                                "reservedReviewCalls",
                                reservedReviews,
                                "unextracted",
                                unextracted,
                                "mentions/assignments/candidates/analyses/decisions/reviews",
                                progress,
                                "activityContract",
                                activity.contractVersion(),
                                "activityStages",
                                activity.stages(),
                                "usdSoFar",
                                String.format("%.4f", usdSoFar)));
            var decision = tracker.observe(pending, leased, unextracted, changed);
            previous = snapshot;
            var backlogZero = pending == 0 && leased == 0 && unextracted == 0;
            var stop = window.decide(clock, decision, backlogZero, changed);
            if ("IDLE".equals(stop) && count("SELECT count(*) FROM event_mention_assignments") == 0) {
                return window.outcome("NO_EVENTS_RESOLVED");
            }
            if ("CONTINUE".equals(stop)) continue;
            return window.outcome(stop);
        }
    }

    private BenchmarkWindow.Outcome awaitAdmissionPreview(Map<String, UUID> articles, Double usageBefore, double maxUsd)
            throws InterruptedException {
        String previous = null;
        var tracker = new BenchmarkProgress();
        var window = BenchmarkWindow.unbounded(POLL.multipliedBy(BenchmarkProgress.QUIET_POLLS));
        var analysisStages = Set.of(
                "OUTBOX",
                "LEGACY_ANALYSIS",
                "CANDIDATE_REFRESH",
                "IMPACT_SIGNATURE",
                "OPEN_HYDRATION",
                "OPEN_ANALYSIS");
        while (true) {
            Thread.sleep(POLL.toMillis());
            var clock = Instant.now();
            var dispatch = BenchmarkDispatchFence.snapshot();
            if (dispatch.stopReason() != null) return window.outcome(dispatch.stopReason());
            var now = usage("WAIT_ADMISSION_PREFLIGHT");
            var usdSoFar = runSpendUsd(usageBefore, now);
            var runDecision = CausalBenchmarkRunGovernor.decide(null, null, usdSoFar, maxUsd);
            if (runDecision.stopRun()) {
                BenchmarkDispatchFence.stop(runDecision.terminalReason());
                return window.outcome(runDecision.terminalReason());
            }
            var activity = BenchmarkActivity.read(db);
            var pending = analysisStages.stream()
                    .map(activity.stages()::get)
                    .filter(Objects::nonNull)
                    .mapToLong(BenchmarkActivity.StageSnapshot::runnable)
                    .sum();
            var leased = analysisStages.stream()
                    .map(activity.stages()::get)
                    .filter(Objects::nonNull)
                    .mapToLong(BenchmarkActivity.StageSnapshot::leased)
                    .sum();
            var unextracted = db.sql("""
                    SELECT count(*) FROM articles a WHERE a.id IN (:ids)
                      AND NOT EXISTS (SELECT 1 FROM event_extraction_runs r WHERE r.article_id = a.id)
                    """)
                    .param("ids", articles.values())
                    .query(Long.class)
                    .single();
            var failedExtractions = db.sql("""
                    SELECT count(*) FROM articles WHERE id IN (:ids) AND processing_state = 'FAILED'
                    """)
                    .param("ids", articles.values())
                    .query(Long.class)
                    .single();
            if (failedExtractions > 0) return window.outcome("EXTRACTION_FAILED");
            var progress = activity.progress() + "/analyses="
                    + count("SELECT count(*) FROM causal_analysis_results") + "/reviewRequests="
                    + count("SELECT count(*) FROM causal_model_review_requests") + "/openAnalyses="
                    + count("SELECT count(*) FROM causal_open_hypothesis_assessments");
            var changed = previous == null || !previous.equals(progress);
            if (changed)
                mark(
                        "admission-progress",
                        Map.of(
                                "pending",
                                pending,
                                "leased",
                                leased,
                                "unextracted",
                                unextracted,
                                "progress",
                                progress,
                                "reviewStagesFenced",
                                true,
                                "usdSoFar",
                                String.format("%.4f", usdSoFar)));
            var decision = tracker.observe(pending, leased, unextracted, changed);
            previous = progress;
            var backlogZero = pending == 0 && leased == 0 && unextracted == 0;
            var stop = window.decide(clock, decision, backlogZero, changed);
            if ("IDLE".equals(stop)) return window.outcome("ADMISSION_READY");
            if (!"CONTINUE".equals(stop)) return window.outcome(stop);
        }
    }

    private static void putObservation(Map<String, Object> result, BenchmarkWindow.Outcome stop) {
        result.put(
                "workDeadline",
                stop.workDeadline() == null ? null : stop.workDeadline().toString());
        result.put(
                "drainedAt", stop.drainedAt() == null ? null : stop.drainedAt().toString());
        result.put(
                "idleConfirmedAt",
                stop.idleConfirmedAt() == null ? null : stop.idleConfirmedAt().toString());
        result.put("idleConfirmationGrace", stop.grace().toString());
    }

    private PaidLimits paidLimits() {
        return new PaidLimits(
                Double.parseDouble(env("CHAINNEWS_BENCHMARK_MAX_USD", "3.00")),
                Long.parseLong(env("CHAINNEWS_BENCHMARK_MAX_CALLS", "2000")),
                Double.parseDouble(env("CHAINNEWS_BENCHMARK_USD_SAFETY_RESERVE", "0.02")));
    }

    private CausalBenchmarkFinalPathReviewExecutor.RoleReviewer finalPathRoleReviewer() {
        var models = new EnumMap<CausalBenchmarkFinalPathReviewExecutor.Role, String>(
                CausalBenchmarkFinalPathReviewExecutor.Role.class);
        models.put(CausalBenchmarkFinalPathReviewExecutor.Role.LUNA, reviewModel("LUNA"));
        models.put(CausalBenchmarkFinalPathReviewExecutor.Role.TERRA, reviewModel("TERRA"));
        models.put(CausalBenchmarkFinalPathReviewExecutor.Role.SOL, reviewModel("SOL"));
        return new CausalBenchmarkFinalPathReviewExecutor.SpringAiRoleReviewer(
                finalPathChatModel(),
                json,
                models,
                Duration.parse(env("CHAINNEWS_BENCHMARK_FINAL_PATH_CALL_TIMEOUT", "PT4M")));
    }

    private OpenAiChatModel finalPathChatModel() {
        var key = System.getenv("CHAINNEWS_OPENROUTER_API_KEY");
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("CHAINNEWS_OPENROUTER_API_KEY is required for final-path review");
        }
        var timeout = Duration.parse(env("CHAINNEWS_BENCHMARK_FINAL_PATH_CALL_TIMEOUT", "PT4M"));
        var options = OpenAiChatOptions.builder()
                .baseUrl(env("CHAINNEWS_OPENROUTER_BASE_URL", "https://openrouter.ai/api/v1"))
                .apiKey(key.strip())
                .model(reviewModel("LUNA"))
                .temperature(0.0)
                .timeout(timeout)
                // An unknown provider outcome is never retried automatically: it could double the charge.
                .maxRetries(0)
                .responseFormat(OpenAiChatModel.ResponseFormat.builder()
                        .type(OpenAiChatModel.ResponseFormat.Type.JSON_OBJECT)
                        .build())
                .build();
        return OpenAiChatModel.builder().options(options).build();
    }

    private String finalPathCapacityBlock(boolean required, PaidLimits paidLimits) {
        if (!required) return null;
        return remainingCallCapacity(paidLimits) <= 0 ? "CALL_LIMIT" : null;
    }

    private long remainingCallCapacity(PaidLimits paidLimits) {
        var state = BenchmarkDispatchFence.snapshot();
        return Math.max(0, paidLimits.maxCalls() - state.calls() - state.reservedReviewCalls());
    }

    private FinalPathRun executeFinalPathReviews(
            Path outDir,
            JsonNode dataset,
            Map<String, UUID> articleIds,
            CausalBenchmarkFinalPathAudit initialAudit,
            Double usageBefore,
            double maxUsd) {
        var outcome = CausalBenchmarkFinalPathReviewCoordinator.execute(
                initialAudit, audit -> pairs(dataset, articleIds, audit), (round, batch) -> {
                    var checkpoint = round == 1
                            ? outDir.resolve("final-path-leg-reviews.json")
                            : outDir.resolve("final-path-leg-reviews-round-%02d.json".formatted(round));
                    var executor = new CausalBenchmarkFinalPathReviewExecutor(
                            new CausalBenchmarkFinalPathReviewExecutor.JdbcDossierLoader(db, causalContext),
                            finalPathRoleReviewer(),
                            finalPathDispatchGate(usageBefore, maxUsd),
                            new CausalBenchmarkFinalPathReviewExecutor.FileJournal(checkpoint, json),
                            json,
                            true);
                    return executor.execute(executor.prepare(batch));
                });
        var reports = new ArrayList<Map<String, Object>>();
        for (int index = 0; index < outcome.rounds().size(); index++) {
            reports.add(finalPathRoundReport(outcome.rounds().get(index), index + 1));
        }
        return new FinalPathRun(
                outcome.audit(), outcome.pairRows(), outcome.execution(), List.copyOf(reports), outcome.stopReason());
    }

    static Map<String, Object> finalPathRoundReport(
            CausalBenchmarkFinalPathReviewExecutor.Execution execution, int round) {
        if (round <= 0) throw new IllegalArgumentException("round must be positive");
        var report = new LinkedHashMap<>(execution.report());
        report.put("round", round);
        // Round reports intentionally retain nullable audit fields such as stopReason.
        return Collections.unmodifiableMap(report);
    }

    private CausalBenchmarkFinalPathReviewExecutor.DispatchGate finalPathDispatchGate(
            Double usageBefore, double maxUsd) {
        var paceBase = Duration.parse(env("CHAINNEWS_BENCHMARK_FINAL_PATH_PACE_BASE", "PT1S"));
        var paceMaximum = Duration.parse(env("CHAINNEWS_BENCHMARK_FINAL_PATH_PACE_MAX", "PT8S"));
        if (paceBase.isNegative() || paceMaximum.isNegative() || paceMaximum.compareTo(paceBase) < 0) {
            throw new IllegalArgumentException("final-path pacing must be non-negative and ordered");
        }
        return new CausalBenchmarkFinalPathReviewExecutor.DispatchGate() {
            private int dispatched;

            @Override
            public void beforeCall(
                    CausalBenchmarkFinalPathReviewExecutor.Role role, CausalBenchmarkFinalPathAudit.ReviewLeg leg) {
                if (dispatched > 0 && !paceBase.isZero()) {
                    var delay = paceBase.multipliedBy(dispatched);
                    if (delay.compareTo(paceMaximum) > 0) delay = paceMaximum;
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new CausalBenchmarkFinalPathReviewExecutor.ReviewHalted(
                                "FINAL_PATH_PACING_INTERRUPTED", interrupted);
                    }
                }
                var usageCheck = usageCheck("FINAL_PATH_" + role.name());
                var current = usageCheck.usageUsd();
                var runDecision = runDecision(
                        usageCheck.unavailableUnsafe() ? "FINAL_PATH_PROVIDER_USAGE_UNAVAILABLE" : null,
                        usageBefore,
                        current,
                        maxUsd);
                if (runDecision.stopRun()) {
                    throw new CausalBenchmarkFinalPathReviewExecutor.ReviewHalted(runDecision.terminalReason());
                }
                BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.FINAL_REVIEW, 0);
                dispatched++;
            }

            @Override
            public void afterCall(
                    CausalBenchmarkFinalPathReviewExecutor.Role role,
                    CausalBenchmarkFinalPathAudit.ReviewLeg leg,
                    CausalBenchmarkFinalPathReviewExecutor.ModelResponse response) {
                BenchmarkDispatchFence.recordUsage(response.inputTokens(), response.outputTokens());
            }
        };
    }

    private static Map<String, Object> dispatchReport() {
        var state = BenchmarkDispatchFence.snapshot();
        var report = new LinkedHashMap<String, Object>();
        report.put("closed", state.closed());
        report.put("paidAnalysisOpen", state.paidAnalysisOpen());
        report.put("paidReviewOpen", state.paidReviewOpen());
        report.put("calls", state.calls());
        report.put("uniqueAnalysisPairs", state.uniqueAnalysisPairs());
        report.put("analysisPairAttempts", state.analysisPairAttempts());
        report.put("reservedReviewCalls", state.reservedReviewCalls());
        report.put("finalReviewReservationKey", state.finalReviewReservationKey());
        report.put("finalReviewReservedCalls", state.finalReviewReservedCalls());
        report.put("uniquePairsByChannel", state.uniquePairsByChannel());
        report.put("exhaustedAnalysisLimits", state.exhaustedAnalysisLimits());
        report.put("frozenManifestPairs", state.frozenManifestPairs());
        report.put("effectiveMaxSearchUniquePairs", state.effectiveMaxSearchUniquePairs());
        report.put("effectiveReservedPropositionUniquePairs", state.effectiveReservedPropositionUniquePairs());
        report.put("effectiveReservedOpenEndpointUniquePairs", state.effectiveReservedOpenEndpointUniquePairs());
        report.put("releasedPropositionUniquePairs", state.releasedPropositionUniquePairs());
        report.put("releasedOpenEndpointUniquePairs", state.releasedOpenEndpointUniquePairs());
        report.put("inputTokens", state.inputTokens());
        report.put("outputTokens", state.outputTokens());
        report.put("usageAccountingComplete", state.usageAccountingComplete());
        report.put("stopReason", state.stopReason());
        return report;
    }

    private record PaidLimits(double maxUsd, long maxCalls, double usdSafetyReserve) {
        private PaidLimits {
            if (!Double.isFinite(maxUsd)
                    || maxUsd <= 0
                    || maxCalls <= 0
                    || !Double.isFinite(usdSafetyReserve)
                    || usdSafetyReserve < 0
                    || usdSafetyReserve >= maxUsd) {
                throw new IllegalArgumentException("live benchmark call and USD limits must be positive");
            }
        }

        BenchmarkDispatchFence.Limits fenceLimits() {
            return new BenchmarkDispatchFence.Limits(
                    maxCalls, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, 0, 0, Long.MAX_VALUE, Long.MAX_VALUE, 0);
        }

        double dispatchStopUsd() {
            return maxUsd - usdSafetyReserve;
        }

        Map<String, Object> report() {
            var report = new LinkedHashMap<String, Object>();
            report.put("maxUsd", maxUsd);
            report.put("usdSafetyReserve", usdSafetyReserve);
            report.put("dispatchStopUsd", dispatchStopUsd());
            report.put("maxCalls", maxCalls);
            report.put("contract", "CALLS_AND_USD_ONLY");
            report.put("localLimitPolicy", "RECORD_LOCALLY_CONTINUE_GLOBAL_FLOW");
            report.put("runDecisionOwner", "CAUSAL_BENCHMARK_RUN_GOVERNOR");
            return Map.copyOf(report);
        }
    }

    private Map<String, Object> backlog() {
        var row = new LinkedHashMap<String, Object>();
        var activity = BenchmarkActivity.read(db);
        row.put("activityContract", activity.contractVersion());
        row.put("activityStages", activity.stages());
        row.put("activityRunnable", activity.runnable());
        row.put("activityLeasedOrDelayed", activity.leased());
        row.put("outboxPending", count("SELECT count(*) FROM outbox_events WHERE status = 'PENDING'"));
        row.put("outboxInProgress", count("SELECT count(*) FROM outbox_events WHERE status = 'IN_PROGRESS'"));
        row.put("groupsReady", count("SELECT count(*) FROM causal_target_groups WHERE status = 'READY'"));
        row.put("groupsClaimed", count("SELECT count(*) FROM causal_target_groups WHERE status = 'CLAIMED'"));
        row.put("reviewWorkPending", count("SELECT count(*) FROM causal_model_review_work WHERE status = 'PENDING'"));
        row.put("reviewWorkClaimed", count("SELECT count(*) FROM causal_model_review_work WHERE status = 'CLAIMED'"));
        row.put(
                "dirtyTargets",
                count("SELECT count(*) FROM candidate_target_state WHERE dirty_revision > processed_revision"));
        row.put("dirtyTargetDetails", db.sql("""
                SELECT target_event_id::text || ' dirty=' || dirty_revision || ' processed=' || processed_revision
                    || ' attempts=' || attempt_count || ' next=' || next_attempt_at
                    || ' error=' || coalesce(last_error_code, '-')
                    || ' ' || CASE
                        WHEN dirty_revision = processed_revision AND last_error_code IS NOT NULL THEN 'terminal'
                        WHEN dirty_revision > processed_revision AND next_attempt_at <= CURRENT_TIMESTAMP THEN 'due'
                        WHEN dirty_revision > processed_revision THEN 'leased'
                        ELSE 'clean'
                    END
                FROM candidate_target_state
                WHERE dirty_revision > processed_revision OR last_error_code IS NOT NULL
                ORDER BY updated_at
                """).query(String.class).list());
        row.put("reviewWork", db.sql("""
                SELECT coalesce(status, '-') || ':' || coalesce(last_error_code, '-') || ':' || count(*)
                FROM causal_model_review_work GROUP BY status, last_error_code ORDER BY 1
                """).query(String.class).list());
        row.put("openHydrationWork", db.sql("""
                SELECT processing_state || ':' || coalesce(last_error_code, '-') || ':' || count(*)
                FROM causal_open_candidate_intake GROUP BY processing_state, last_error_code ORDER BY 1
                """).query(String.class).list());
        row.put("openHypothesisWork", db.sql("""
                SELECT status || ':' || coalesce(completion_code, last_error_code, '-') || ':' || count(*)
                FROM causal_open_hypothesis_work GROUP BY status, completion_code, last_error_code ORDER BY 1
                """).query(String.class).list());
        row.put("openReviewWork", db.sql("""
                SELECT tier || ':' || status || ':' || coalesce(last_error_code, '-') || ':' || count(*)
                FROM causal_open_model_review_work GROUP BY tier, status, last_error_code ORDER BY 1
                """).query(String.class).list());
        row.put("openAssessments", count("SELECT count(*) FROM causal_open_hypothesis_assessments"));
        row.put("openReviews", count("SELECT count(*) FROM causal_open_model_reviews"));
        row.put("openDecisions", count("SELECT count(*) FROM causal_open_decisions"));
        row.put(
                "oldestPendingSeconds",
                db.sql("""
                SELECT extract(epoch FROM (CURRENT_TIMESTAMP - min(created_at)))::text
                FROM outbox_events WHERE status IN ('PENDING', 'IN_PROGRESS')
                """).query(String.class).optional().orElse(null));
        return row;
    }

    // ---- evaluation --------------------------------------------------------------------------------------

    private Map<String, Object> extractionPreflight(JsonNode dataset) {
        var article = dataset.path("articles").get(0);
        var id = article.path("id").asString();
        var model = environment.getProperty("chainnews.events.extraction.model", "openai/gpt-5.6-luna");
        var passed = new LinkedHashMap<String, Object>();
        passed.put("article", id);
        passed.put("model", model);
        passed.put("stage", "extraction-configuration");
        passed.put("providerCall", false);
        passed.put("reason", "FIRST_INGESTION_IS_THE_FAIL_CLOSED_PROVIDER_CHECK");
        passed.put("outcome", "PASSED");
        return passed;
    }

    private Map<String, String> extractionModels() {
        return Map.of(
                "extraction", environment.getProperty("chainnews.events.extraction.model", "openai/gpt-5.6-luna"),
                "luna", environment.getProperty("chainnews.causality.standard-model-route", "openai/gpt-5.6-luna"),
                "terra", environment.getProperty("chainnews.causality.terra-model-route", "openai/gpt-5.6-luna"),
                "sol", environment.getProperty("chainnews.causality.sol-model-route", "openai/gpt-5.6-luna"));
    }

    private Map<String, Object> extractionFailure(String article, String code, int attempts) {
        var row = new LinkedHashMap<String, Object>();
        row.put("article", article);
        row.put("model", environment.getProperty("chainnews.events.extraction.model", "openai/gpt-5.6-luna"));
        row.put("stage", "extraction");
        row.put("attempts", attempts);
        row.put("code", code);
        return row;
    }

    private static List<Map<String, Object>> extractionFailures(List<Map<String, Object>> articles) {
        var failures = new ArrayList<Map<String, Object>>();
        for (var article : articles) {
            var failure = article.get("extractionFailure");
            if (failure instanceof Map<?, ?> row) {
                var copy = new LinkedHashMap<String, Object>();
                row.forEach((key, value) -> copy.put(String.valueOf(key), value));
                failures.add(copy);
            }
        }
        return failures;
    }

    private List<Map<String, Object>> articles(JsonNode dataset, Map<String, UUID> ids) {
        var result = new ArrayList<Map<String, Object>>();
        for (var article : dataset.path("articles")) {
            var key = article.path("id").asString();
            var row = new LinkedHashMap<String, Object>();
            row.put("id", key);
            row.put("title", article.path("title").asString());
            var state = db.sql("""
                    SELECT processing_state, extraction_failure_code, extraction_failure_attempts
                    FROM articles WHERE id = :id
                    """)
                    .param("id", ids.get(key))
                    .query((rs, n) -> {
                        var found = new LinkedHashMap<String, Object>();
                        found.put("processingState", rs.getString("processing_state"));
                        found.put("code", rs.getString("extraction_failure_code"));
                        found.put(
                                "attempts",
                                rs.getObject("extraction_failure_attempts") == null
                                        ? null
                                        : rs.getInt("extraction_failure_attempts"));
                        return found;
                    })
                    .single();
            row.put("processingState", state.get("processingState"));
            if (state.get("code") != null) {
                var failure = extractionFailure(
                        key, String.valueOf(state.get("code")), ((Number) state.get("attempts")).intValue());
                row.put("extractionFailure", failure);
            }
            row.put(
                    "mentions",
                    db.sql("""
                    SELECT m.id AS mention_id, m.mention_index, m.event_type, m.raw_type_label,
                           m.classification_state, m.modality, m.statement,
                           a.event_id, e.canonical_type,
                           (SELECT json_build_object('outcome', d.outcome, 'reason', d.reason,
                                   'selectedCandidate', d.selected_candidate_event_id,
                                   'resolvedEvent', d.resolved_event_id, 'policy', d.resolution_policy_version,
                                   'verification', d.verification_results)::text
                            FROM event_resolution_decisions d WHERE d.mention_id = m.id
                            ORDER BY d.created_at DESC LIMIT 1) AS resolution,
                           (SELECT to_jsonb(ev) ->> 'identity_status' FROM events ev WHERE ev.id = a.event_id) AS identity
                    FROM event_extraction_runs r JOIN event_mentions m ON m.extraction_run_id = r.id
                    LEFT JOIN event_mention_assignments a ON a.mention_id = m.id AND a.active
                    LEFT JOIN events e ON e.id = a.event_id
                    WHERE r.article_id = :id ORDER BY r.created_at, m.mention_index
                    """)
                            .param("id", ids.get(key))
                            .query((rs, n) -> {
                                var m = new LinkedHashMap<String, Object>();
                                m.put("type", rs.getString("event_type"));
                                m.put("rawTypeLabel", rs.getString("raw_type_label"));
                                m.put("classificationState", rs.getString("classification_state"));
                                m.put("modality", rs.getString("modality"));
                                m.put("statement", rs.getString("statement"));
                                m.put("eventId", rs.getString("event_id"));
                                m.put("eventType", rs.getString("canonical_type"));
                                m.put("identity", rs.getString("identity"));
                                var resolution = rs.getString("resolution");
                                m.put("resolution", resolution == null ? null : json.readTree(resolution));
                                var mentionId = rs.getObject("mention_id", UUID.class);
                                m.put("entities", diagnostic(() -> mentionEntities(mentionId)));
                                return (Map<String, Object>) m;
                            })
                            .list());
            row.put(
                    "relationClaims",
                    db.sql("""
                    SELECT c.kind, c.cue, c.hedged, c.negated, c.attribution
                    FROM event_extraction_runs r JOIN event_relation_claims c ON c.extraction_run_id = r.id
                    WHERE r.article_id = :id
                    """)
                            .param("id", ids.get(key))
                            .query((rs, n) -> Map.<String, Object>of(
                                    "kind",
                                    String.valueOf(rs.getString("kind")),
                                    "cue",
                                    String.valueOf(rs.getString("cue")),
                                    "hedged",
                                    rs.getBoolean("hedged"),
                                    "negated",
                                    rs.getBoolean("negated"),
                                    "attribution",
                                    String.valueOf(rs.getString("attribution"))))
                            .list());
            result.add(row);
        }
        return result;
    }

    private Map<String, Object> runtimeDatasetPreflight(
            JsonNode dataset, Map<String, UUID> ids, Set<String> selectedPairKeys) {
        if (!dataset.path("diagnosticProfile").isObject()) {
            return Map.of("outcome", "NOT_APPLICABLE", "reason", "FULL_CORPUS");
        }
        var goldEquivalence = new CausalBenchmarkGoldEquivalence(db, dataset, ids);
        var resolutions = new ArrayList<CausalBenchmarkRuntimePreflight.PairResolution>();
        for (var pair : dataset.path("pairs")) {
            var proposition = CausalBenchmarkPropositionMatcher.read(db, dataset, pair, ids);
            String preferredCause = null;
            String preferredEffect = null;
            var sourceClaimPair = proposition.runtimePair();
            if (sourceClaimPair.isPresent()) {
                preferredCause = sourceClaimPair.get().causeEventId().toString();
                preferredEffect = sourceClaimPair.get().effectEventId().toString();
            }
            var causeEndpoints = goldEquivalence.runtimeSideEndpoints(pair, "cause");
            var effectEndpoints = goldEquivalence.runtimeSideEndpoints(pair, "effect");
            resolutions.add(new CausalBenchmarkRuntimePreflight.PairResolution(
                    pair.path("id").asString(),
                    pair.path("expectedDecision").asString(),
                    causeEndpoints.allEndpointIds(),
                    effectEndpoints.allEndpointIds(),
                    causeEndpoints.primaryEndpointIds(),
                    effectEndpoints.primaryEndpointIds(),
                    preferredCause,
                    preferredEffect));
        }
        var articleIds = List.copyOf(ids.values());
        var mentions =
                db.sql("""
                SELECT count(DISTINCT mention.id)
                FROM event_mentions mention
                JOIN event_extraction_runs run ON run.id=mention.extraction_run_id
                WHERE run.article_id IN (:articles)
                """).param("articles", articleIds).query(Long.class).single();
        var events = db.sql("""
                SELECT count(DISTINCT assignment.event_id)
                FROM event_mention_assignments assignment
                JOIN event_mentions mention ON mention.id=assignment.mention_id
                JOIN event_extraction_runs run ON run.id=mention.extraction_run_id
                WHERE assignment.active AND run.article_id IN (:articles)
                """).param("articles", articleIds).query(Long.class).single();
        var report =
                new LinkedHashMap<>(CausalBenchmarkRuntimePreflight.evaluate(dataset, resolutions, mentions, events));
        var selectedPairPreflight = goldEquivalence.selectedPairPreflight(selectedPairKeys);
        report.put("selectedPairPreflight", selectedPairPreflight);
        if ("FAILED".equals(selectedPairPreflight.get("outcome"))) report.put("outcome", "FAILED");
        return Map.copyOf(report);
    }

    private List<Map<String, Object>> pairs(JsonNode dataset, Map<String, UUID> ids) {
        return pairs(dataset, ids, CausalBenchmarkFinalPathAudit.load(db));
    }

    private List<Map<String, Object>> pairs(
            JsonNode dataset, Map<String, UUID> ids, CausalBenchmarkFinalPathAudit finalPathAudit) {
        var result = new ArrayList<Map<String, Object>>();
        var goldEquivalence = new CausalBenchmarkGoldEquivalence(db, dataset, ids);
        for (var pair : dataset.path("pairs")) {
            var causeMatches = endpointMatches(
                    dataset, pair, "cause", ids.get(pair.path("cause").asString()));
            var effectMatches = endpointMatches(
                    dataset, pair, "effect", ids.get(pair.path("effect").asString()));
            var causes = causeMatches.events();
            var effects = effectMatches.events();
            var propositionTrace = CausalBenchmarkPropositionMatcher.read(db, dataset, pair, ids);
            Map<String, Object> best = null;
            var sourceClaimPair = propositionTrace.runtimePair();
            if (sourceClaimPair.isPresent()) {
                best = trace(
                        sourceClaimPair.get().causeEventId().toString(),
                        sourceClaimPair.get().effectEventId().toString());
                best.put("runtimeEndpointSource", "SOURCE_CLAIM");
            }
            for (var cause : causes) {
                for (var effect : effects) {
                    if (cause.getKey().equals(effect.getKey())) continue;
                    var trace = trace(cause.getKey(), effect.getKey());
                    trace.put("causeType", cause.getValue());
                    trace.put("effectType", effect.getValue());
                    if (best == null || rank(trace) > rank(best)) best = trace;
                }
            }
            for (var cause : causeMatches.endpointIds()) {
                for (var effect : effectMatches.endpointIds()) {
                    if (coverageEndpointId(cause).equals(coverageEndpointId(effect))) continue;
                    var trace = CausalBenchmarkOpenTrace.read(db, cause, effect);
                    if (best == null || rank(trace) > rank(best)) best = trace;
                }
            }
            var row = new LinkedHashMap<String, Object>();
            row.put("id", pair.path("id").asString());
            row.put("label", pair.path("label").asString());
            row.put("kind", pair.path("kind").asString());
            row.put("cause", pair.path("cause").asString());
            row.put("effect", pair.path("effect").asString());
            row.put("causeEvents", causes.size());
            row.put("effectEvents", effects.size());
            row.put("causeMentionEndpoints", causeMatches.endpointIds());
            row.put("effectMentionEndpoints", effectMatches.endpointIds());
            row.put("causeCategoryCompatible", causeMatches.categoryCompatible());
            row.put("effectCategoryCompatible", effectMatches.categoryCompatible());
            // REL-34: the participants of each side, so a lost pair shows the entity it was lost on.
            row.put(
                    "causeEntities",
                    diagnostic(() ->
                            sideEntities(ids.get(pair.path("cause").asString()), types(pair.path("causeTypes")))));
            row.put(
                    "effectEntities",
                    diagnostic(() ->
                            sideEntities(ids.get(pair.path("effect").asString()), types(pair.path("effectTypes")))));
            var stage = causeMatches.endpointIds().isEmpty()
                    ? "NO_CAUSE_ENDPOINT"
                    : effectMatches.endpointIds().isEmpty()
                            ? "NO_EFFECT_ENDPOINT"
                            : best == null ? "SAME_EVENT" : String.valueOf(best.get("stage"));
            row.put("stage", stage);
            row.put("best", best);
            row.put("channel", best == null ? null : best.get("channel"));
            row.put("rank", best == null ? null : best.get("rank"));
            row.put("evidenceLevel", best == null ? null : best.get("evidenceLevel"));
            row.put("tier", best == null ? null : best.get("tier"));
            row.put("costUsd", best == null ? null : best.get("costUsd"));
            row.put("mechanismStepCount", best == null ? 0 : best.getOrDefault("mechanismStepCount", 0));
            row.put("groundedMechanism", best != null && Boolean.TRUE.equals(best.get("groundedMechanism")));
            if ("IMPLICIT_MECHANISM".equals(pair.path("inferenceMode").asString())) {
                var pathAudit = finalPathAudit.find(causeMatches.endpointIds(), effectMatches.endpointIds());
                row.put("finalPathAudit", pathAudit.report());
                row.put("finalPathAuditAccepted", CausalBenchmarkFinalPathAudit.confirmed(pathAudit, best));
                row.put("finalPathAuditDecision", CausalBenchmarkFinalPathAudit.decision(pathAudit, best));
            } else {
                row.put(
                        "finalPathAudit",
                        Map.of(
                                "status",
                                "NOT_APPLICABLE",
                                "graphLoadedOnce",
                                true,
                                "graphEdgeCount",
                                finalPathAudit.edgeCount()));
                row.put("finalPathAuditAccepted", false);
                row.put("finalPathAuditDecision", "NOT_APPLICABLE");
            }
            row.put("funnelLoss", best == null ? stage : best.getOrDefault("funnelLoss", stage));
            var endpointsPresent = !causeMatches.endpointIds().isEmpty()
                    && !effectMatches.endpointIds().isEmpty();
            row.put("endpointsPresent", endpointsPresent);
            row.put("causeEventId", best == null ? null : best.get("sourceEventId"));
            row.put("effectEventId", best == null ? null : best.get("targetEventId"));
            row.put(
                    "selectedEndpointCompatible",
                    best != null
                            && CausalBenchmarkEndpointMatcher.containsEndpoint(
                                    causeMatches.endpointIds(), best.get("sourceEventId"))
                            && CausalBenchmarkEndpointMatcher.containsEndpoint(
                                    effectMatches.endpointIds(), best.get("targetEventId")));
            row.put("proposition", propositionTrace.extracted());
            row.put("propositionTrace", propositionTrace.report());
            var storedProposition = Boolean.TRUE.equals(row.get("proposition"));
            var anyCanonical = goldEquivalence.hasActiveCanonicalProposition(pair);
            var canonical = best != null
                    && goldEquivalence.isActiveCanonicalProposition(
                            best.get("sourceEventId"), best.get("targetEventId"));
            var pending = pendingProposition(causes, effects, false);
            var pendingVisible = pendingProposition(causes, effects, true);
            var candidateBinding = canonical || pendingVisible;
            row.put("canonicalProposition", canonical);
            row.put("anyCanonicalProposition", anyCanonical);
            row.put("pendingProposition", pending);
            row.put("pendingPropositionVisible", pendingVisible);
            row.put("candidateBinding", candidateBinding);
            row.put(
                    "propositionFirstLoss",
                    PropositionLoss.firstStage(
                            storedProposition,
                            propositionTrace.status(),
                            endpointsPresent,
                            candidateBinding,
                            canonical));
            row.put(
                    "propositionLoss",
                    storedProposition
                            ? PropositionLoss.stage(true, pending, pendingVisible, canonical)
                            : propositionTrace.status());
            var rankValue = row.get("rank") instanceof Number number ? number.intValue() : null;
            var forbidden = Set.of("NONE", "REVERSED", "COMMON_CAUSE", "WRONG_BINDING");
            row.put(
                    "junk",
                    rankValue != null
                            && rankValue <= 20
                            && forbidden.contains(pair.path("label").asString()));
            result.add(row);
        }
        return result;
    }

    private Map<String, Object> trace(String source, String target) {
        var t = new LinkedHashMap<String, Object>();
        t.put("sourceEventId", source);
        t.put("targetEventId", target);
        var candidate = db.sql("""
                SELECT status FROM causal_candidates WHERE source_event_id = CAST(:s AS UUID)
                  AND target_event_id = CAST(:t AS UUID) ORDER BY activated_at DESC NULLS LAST LIMIT 1
                """)
                .param("s", source)
                .param("t", target)
                .query(String.class)
                .optional();
        t.put("candidate", candidate.orElse(null));
        t.put("eligibility", eligibility(source, target));
        // Causality side of the pair: every analysis group of the target with this pair's status (diagnoses a
        // candidate that never gets analysed).
        t.put(
                "analysisGroups",
                db.sql("""
                SELECT g.target_generation || ':' || g.status || ':' || g.origin || ':pair=' || coalesce(p.status, '-')
                       || coalesce(':' || p.last_error_code, '')
                FROM causal_target_groups g
                LEFT JOIN causal_group_pairs p ON p.group_id = g.group_id AND p.source_event_id = CAST(:s AS UUID)
                WHERE g.target_event_id = CAST(:t AS UUID)
                ORDER BY g.target_generation
                """)
                        .param("s", source)
                        .param("t", target)
                        .query(String.class)
                        .list());
        t.put(
                "causalityCurrentGeneration",
                db.sql("""
                SELECT current_generation FROM causal_target_state WHERE target_event_id = CAST(:t AS UUID)
                """).param("t", target).query(Long.class).optional().orElse(null));
        var selection = db.sql("""
                SELECT to_jsonb(r) - 'source_facts_fingerprint' - 'evaluation_fingerprint' FROM candidate_selection_results r
                WHERE source_event_id = CAST(:s AS UUID) AND target_event_id = CAST(:t AS UUID)
                ORDER BY created_at DESC LIMIT 1
                """)
                .param("s", source)
                .param("t", target)
                .query(String.class)
                .optional()
                .orElse(null);
        t.put("selection", selection);
        if (selection != null) {
            var selected = json.readTree(selection);
            if (!selected.path("origin").asString("").isBlank())
                t.put("channel", selected.path("origin").asString());
            if (selected.path("rank").isNumber())
                t.put("rank", selected.path("rank").asInt());
        }
        var analysis = db.sql("""
                WITH latest_analysis AS (
                    SELECT conclusion || '|' || coalesce(temporal_plausibility, '') AS summary,
                           coalesce(jsonb_array_length(result #> '{assessment,mechanismChain}'), 0) AS step_count,
                           coalesce(jsonb_array_length(result #> '{assessment,mechanismChain}'), 0) > 0
                           AND NOT EXISTS (
                               SELECT 1 FROM jsonb_array_elements(
                                   coalesce(result #> '{assessment,mechanismChain}', '[]'::jsonb)) step
                               WHERE step ->> 'support' = 'HYPOTHETICAL'
                                  OR jsonb_array_length(coalesce(step -> 'evidenceIds', '[]'::jsonb)) = 0
                           ) AS grounded
                    FROM causal_analysis_results
                    WHERE source_event_id = CAST(:s AS UUID) AND target_event_id = CAST(:t AS UUID)
                    ORDER BY completed_at DESC LIMIT 1
                ), latest_accepted_review AS (
                    SELECT coalesce(jsonb_array_length(
                                   review.result #> '{finalAdjudication,mechanismSteps}'), 0) AS step_count,
                           coalesce(jsonb_array_length(
                                   review.result #> '{finalAdjudication,mechanismSteps}'), 0) > 0
                           AND NOT EXISTS (
                               SELECT 1 FROM jsonb_array_elements(coalesce(
                                   review.result #> '{finalAdjudication,mechanismSteps}', '[]'::jsonb)) step
                               WHERE step ->> 'supportBasis' <> 'CASE_EVIDENCE'
                                  OR jsonb_array_length(coalesce(step -> 'evidenceIds', '[]'::jsonb)) = 0
                           ) AS grounded
                    FROM causal_model_reviews review
                    JOIN relation_hypotheses hypothesis ON hypothesis.hypothesis_id = review.hypothesis_id
                    WHERE hypothesis.source_event_id = CAST(:s AS UUID)
                      AND hypothesis.target_event_id = CAST(:t AS UUID)
                      AND review.outcome = 'LLM_ACCEPT'
                    ORDER BY review.reviewed_at DESC LIMIT 1
                )
                SELECT analysis.summary,
                       greatest(analysis.step_count, coalesce(review.step_count, 0)) AS step_count,
                       CASE WHEN coalesce(review.step_count, 0) > analysis.step_count
                            THEN review.grounded ELSE analysis.grounded END AS grounded
                FROM latest_analysis analysis LEFT JOIN latest_accepted_review review ON TRUE
                """)
                .param("s", source)
                .param("t", target)
                .query((rs, n) -> new LiveAnalysisTrace(
                        rs.getString("summary"), rs.getInt("step_count"), rs.getBoolean("grounded")))
                .optional();
        t.put("analysis", analysis.map(LiveAnalysisTrace::summary).orElse(null));
        t.put("mechanismStepCount", analysis.map(LiveAnalysisTrace::stepCount).orElse(0));
        t.put("groundedMechanism", analysis.map(LiveAnalysisTrace::grounded).orElse(false));
        var hypothesis = db.sql("""
                SELECT hypothesis_id FROM relation_hypotheses
                WHERE source_event_id = CAST(:s AS UUID) AND target_event_id = CAST(:t AS UUID)
                """)
                .param("s", source)
                .param("t", target)
                .query(UUID.class)
                .optional();
        if (hypothesis.isPresent()) {
            t.put(
                    "decisions",
                    db.sql("""
                    SELECT outcome || ':' || authority || ':' || reason_codes::text FROM causal_decisions
                    WHERE hypothesis_id = :h ORDER BY decision_version
                    """).param("h", hypothesis.get()).query(String.class).list());
            t.put(
                    "reviews",
                    db.sql("""
                    SELECT model_tier || ':' || outcome || ':' || CASE
                        WHEN outcome = 'TECHNICAL_BLOCKED' THEN coalesce((
                            SELECT string_agg(code, ',' ORDER BY code)
                            FROM jsonb_array_elements_text(hard_block_codes) AS code
                        ), '-')
                        ELSE coalesce(result ->> 'relationType', '-')
                    END
                    FROM causal_model_reviews
                    WHERE hypothesis_id = :h ORDER BY reviewed_at
                    """).param("h", hypothesis.get()).query(String.class).list());
            t.put(
                    "evidenceLevel",
                    db.sql("""
                    SELECT evidence_level FROM causal_decisions
                    WHERE hypothesis_id = :h AND evidence_level IS NOT NULL
                    ORDER BY decision_version DESC LIMIT 1
                    """)
                            .param("h", hypothesis.get())
                            .query(String.class)
                            .optional()
                            .orElse(null));
            t.put(
                    "reviewDetails",
                    db.sql("""
                    SELECT causal_model_reviews.review_id::text AS review_id,
                           model_tier, causal_model_reviews.outcome, result ->> 'reasonCodes' AS reasons,
                           escalation_reason_codes::text AS escalation_reasons,
                           hard_block_codes::text AS blocks, result ->> 'temporalBasis' AS temporal,
                           result ->> 'mechanismStatus' AS mechanism,
                           result ->> 'alternativeCauseAssessment' AS alternatives, result ->> 'rationale' AS rationale,
                           application.outcome AS application_outcome,
                           application.prior_decision_id::text AS prior_decision_id,
                           application.semantic_state, application.scheduling_state, application.reason_code,
                           applied.decision_id::text AS applied_decision_id,
                           applied.outcome AS applied_decision_outcome,
                           applied.reason_codes::text AS applied_reason_codes,
                           EXISTS (
                               SELECT 1 FROM causal_model_review_requests forwarded
                               WHERE forwarded.previous_review_id=causal_model_reviews.review_id
                                 AND forwarded.next_tier='SOL'
                           ) AS forwarded_to_sol,
                           (SELECT max(work.attempt_count) FROM causal_model_review_work work
                             JOIN causal_model_review_requests req ON req.request_id = work.request_id
                             WHERE req.hypothesis_id = causal_model_reviews.hypothesis_id) AS attempt
                    FROM causal_model_reviews
                    LEFT JOIN causal_model_review_applications application
                      ON application.review_id=causal_model_reviews.review_id
                    LEFT JOIN causal_decisions applied ON applied.review_id=causal_model_reviews.review_id
                    WHERE causal_model_reviews.hypothesis_id = :h ORDER BY reviewed_at
                    """)
                            .param("h", hypothesis.get())
                            .query((rs, n) -> {
                                var review = new LinkedHashMap<String, Object>();
                                review.put("reviewId", rs.getString("review_id"));
                                review.put("tier", rs.getString("model_tier"));
                                review.put("outcome", rs.getString("outcome"));
                                review.put("reasonCodes", rs.getString("reasons"));
                                review.put("escalationReasonCodes", rs.getString("escalation_reasons"));
                                review.put("hardBlockCodes", rs.getString("blocks"));
                                var failure = TechnicalFailure.classify(firstBlock(rs.getString("blocks")));
                                if ("TECHNICAL_BLOCKED".equals(rs.getString("outcome"))) {
                                    review.put("category", failure.category());
                                    review.put("stage", failure.stage());
                                    review.put("attempt", rs.getObject("attempt") == null ? 0 : rs.getInt("attempt"));
                                }
                                review.put("temporalBasis", rs.getString("temporal"));
                                review.put("mechanismStatus", rs.getString("mechanism"));
                                review.put("alternatives", rs.getString("alternatives"));
                                review.put("rationale", rs.getString("rationale"));
                                var application = new LinkedHashMap<String, Object>();
                                application.put(
                                        "outcome",
                                        rs.getString("application_outcome") == null
                                                ? rs.getBoolean("forwarded_to_sol")
                                                        ? "FORWARDED_TO_SOL"
                                                        : "NOT_RECORDED"
                                                : rs.getString("application_outcome"));
                                application.put("priorDecisionId", rs.getString("prior_decision_id"));
                                application.put("semanticState", rs.getString("semantic_state"));
                                application.put("schedulingState", rs.getString("scheduling_state"));
                                application.put("reasonCode", rs.getString("reason_code"));
                                application.put("resultDecisionId", rs.getString("applied_decision_id"));
                                application.put("resultOutcome", rs.getString("applied_decision_outcome"));
                                application.put("resultReasonCodes", rs.getString("applied_reason_codes"));
                                review.put("application", Collections.unmodifiableMap(application));
                                return (Map<String, Object>) review;
                            })
                            .list());
        }
        @SuppressWarnings("unchecked")
        var decisions = (List<String>) t.getOrDefault("decisions", List.of());
        @SuppressWarnings("unchecked")
        var reviews = (List<String>) t.getOrDefault("reviews", List.of());
        var latest = decisions.isEmpty() ? null : decisions.getLast();
        t.put(
                "verdict",
                latest == null
                        ? "NO_DECISION"
                        : latest.startsWith("ACCEPT:POLICY")
                                ? "ACCEPTED_POLICY"
                                : latest.startsWith("ACCEPT:LLM")
                                        ? "ACCEPTED_LLM_SHADOW"
                                        : latest.startsWith("REJECT") ? "REJECTED" : "DEFERRED");
        t.put(
                "stage",
                !reviews.isEmpty()
                        ? "REVIEWED"
                        : latest != null
                                ? "DECIDED"
                                : analysis.isPresent()
                                        ? "ANALYZED"
                                        : candidate.isPresent() ? "CANDIDATE" : "NO_CANDIDATE");
        @SuppressWarnings("unchecked")
        var details = (List<Map<String, Object>>) t.getOrDefault("reviewDetails", List.of());
        if (!details.isEmpty()) t.put("tier", details.getLast().get("tier"));
        t.put("costUsd", hypothesis.isPresent() ? hypothesisCost(hypothesis.get()) : null);
        t.put("funnelLoss", t.get("stage"));
        return t;
    }

    private record LiveAnalysisTrace(String summary, int stepCount, boolean grounded) {}

    private static String firstBlock(String blocks) {
        if (blocks == null || blocks.isBlank()) return "";
        var text = blocks.replace("[", "").replace("]", "").replace("\"", "").trim();
        var comma = text.indexOf(',');
        return comma < 0 ? text : text.substring(0, comma).trim();
    }

    /** A pending binding on one side of the pair. {@code visible} also requires an admissible other endpoint. */
    private boolean pendingProposition(
            List<Map.Entry<String, String>> causes, List<Map.Entry<String, String>> effects, boolean visible) {
        if (causes.isEmpty() || effects.isEmpty()) return false;
        var causeIds =
                causes.stream().map(entry -> UUID.fromString(entry.getKey())).toList();
        var effectIds =
                effects.stream().map(entry -> UUID.fromString(entry.getKey())).toList();
        if (!visible) {
            var ids = new ArrayList<UUID>(causeIds);
            ids.addAll(effectIds);
            return db.sql("""
                    SELECT count(*) FROM event_relation_proposition_pending
                    WHERE status IN ('PENDING_CAUSE_BINDING', 'PENDING_EFFECT_BINDING')
                      AND resolved_event_id IN (:ids)
                    """).param("ids", ids).query(Long.class).single() > 0;
        }
        return db.sql("""
                SELECT count(*) FROM event_relation_proposition_pending pending
                WHERE pending.status IN ('PENDING_CAUSE_BINDING', 'PENDING_EFFECT_BINDING')
                  AND (
                    (pending.unresolved_side = 'EFFECT' AND pending.resolved_event_id IN (:causes)
                      AND pending.admissible_event_ids && CAST(:effectArray AS uuid[]))
                    OR (pending.unresolved_side = 'CAUSE' AND pending.resolved_event_id IN (:effects)
                      AND pending.admissible_event_ids && CAST(:causeArray AS uuid[]))
                  )
                """)
                        .param("causes", causeIds)
                        .param("effects", effectIds)
                        .param("effectArray", uuidArray(effectIds))
                        .param("causeArray", uuidArray(causeIds))
                        .query(Long.class)
                        .single()
                > 0;
    }

    private static String uuidArray(List<UUID> ids) {
        return "{" + ids.stream().map(UUID::toString).collect(Collectors.joining(",")) + "}";
    }

    private static int rank(Map<String, Object> trace) {
        var verdict = switch (String.valueOf(trace.get("verdict"))) {
            case "ACCEPTED_POLICY" -> 50;
            case "ACCEPTED_LLM_SHADOW" -> 40;
            case "DEFERRED" -> 20;
            case "REJECTED" -> 10;
            default -> 0;
        };
        var stage = switch (String.valueOf(trace.get("stage"))) {
            case "REVIEWED" -> 4;
            case "DECIDED" -> 3;
            case "ANALYZED" -> 2;
            case "CANDIDATE" -> 1;
            default -> 0;
        };
        return verdict + stage;
    }

    private List<Map.Entry<String, String>> events(UUID articleId, List<String> types) {
        return db
                .sql("""
                SELECT DISTINCT a.event_id::text AS id, e.canonical_type AS type
                FROM event_extraction_runs r JOIN event_mentions m ON m.extraction_run_id = r.id
                JOIN event_mention_assignments a ON a.mention_id = m.id AND a.active
                JOIN events e ON e.id = a.event_id
                WHERE r.article_id = :id
                """)
                .param("id", articleId)
                .query((rs, n) -> (Map.Entry<String, String>)
                        new AbstractMap.SimpleImmutableEntry<>(rs.getString("id"), rs.getString("type")))
                .list()
                .stream()
                .filter(e -> types.isEmpty() || types.contains(e.getValue()))
                .toList();
    }

    private static List<String> types(JsonNode node) {
        var result = new ArrayList<String>();
        node.forEach(type -> result.add(type.asString()));
        return result;
    }

    /** ACCEPT decisions are partitioned into gold-equivalent, explicit incidental, and unexpected relations. */
    private CausalBenchmarkGoldEquivalence.AcceptedAudit acceptedRelationAudit(
            JsonNode dataset, Map<String, UUID> ids) {
        var titleByArticle = new LinkedHashMap<UUID, String>();
        dataset.path("articles")
                .forEach(a -> titleByArticle.put(
                        ids.get(a.path("id").asString()),
                        a.path("id").asString() + " " + a.path("title").asString()));
        var accepted = new ArrayList<Map<String, Object>>();
        accepted.addAll(db.sql("""
                SELECT h.source_event_id::text AS s, h.target_event_id::text AS t, d.outcome, d.authority
                FROM relation_hypotheses h JOIN causal_decisions d ON d.decision_id = h.latest_decision_id
                WHERE d.outcome = 'ACCEPT'
                """)
                .query((rs, n) -> {
                    var row = new LinkedHashMap<String, Object>();
                    row.put("source", rs.getString("s"));
                    row.put("target", rs.getString("t"));
                    row.put("authority", rs.getString("authority"));
                    return (Map<String, Object>) row;
                })
                .list());
        accepted.addAll(db.sql("""
                SELECT CASE WHEN candidate.source_event_id IS NULL
                            THEN 'mention:' || candidate.source_endpoint_id::text
                            ELSE candidate.source_event_id::text END AS s,
                       CASE WHEN candidate.target_event_id IS NULL
                            THEN 'mention:' || candidate.target_endpoint_id::text
                            ELSE candidate.target_event_id::text END AS t,
                       decision.authoritative_tier AS authority
                FROM causal_open_decisions decision
                JOIN causal_open_candidate_intake intake ON intake.hypothesis_id=decision.hypothesis_id
                JOIN candidate_open_hypotheses candidate ON candidate.candidate_id=intake.candidate_id
                WHERE decision.outcome IN ('LLM_ACCEPT', 'ACCEPT')
                """)
                .query((rs, n) -> {
                    var row = new LinkedHashMap<String, Object>();
                    row.put("source", rs.getString("s"));
                    row.put("target", rs.getString("t"));
                    row.put("authority", rs.getString("authority"));
                    return (Map<String, Object>) row;
                })
                .list());
        accepted.forEach(row -> {
            row.put("sourceArticles", endpointArticles(String.valueOf(row.get("source")), titleByArticle));
            row.put("targetArticles", endpointArticles(String.valueOf(row.get("target")), titleByArticle));
            var source = String.valueOf(row.get("source"));
            var target = String.valueOf(row.get("target"));
            if (!source.startsWith("mention:") && !target.startsWith("mention:")) {
                row.put("sourceType", eventType(source));
                row.put("targetType", eventType(target));
                row.put("sourceStatement", statement(source));
                row.put("targetStatement", statement(target));
                row.put("caseTrace", trace(source, target));
            }
        });
        return new CausalBenchmarkGoldEquivalence(db, dataset, ids).classifyAccepted(accepted);
    }

    private boolean hasGroundedAuxiliaryEvidence(String source, String target) {
        return db.sql("""
                SELECT EXISTS (
                    SELECT 1 FROM candidate_claim_links
                    WHERE status='ACTIVE' AND cause_event_id=:source AND effect_event_id=:target
                    UNION ALL
                    SELECT 1 FROM candidate_proposition_links
                    WHERE status='ACTIVE' AND cause_event_id=:source AND effect_event_id=:target
                )
                """)
                .param("source", UUID.fromString(source))
                .param("target", UUID.fromString(target))
                .query(Boolean.class)
                .single();
    }

    private List<String> endpointArticles(String endpointId, Map<UUID, String> titles) {
        if (!endpointId.startsWith("mention:")) return articlesOf(endpointId, titles);
        return db.sql("""
                SELECT DISTINCT run.article_id FROM event_mentions mention
                JOIN event_extraction_runs run ON run.id=mention.extraction_run_id
                WHERE mention.id=:id
                """).param("id", coverageEndpointId(endpointId)).query(UUID.class).list().stream()
                .map(id -> titles.getOrDefault(id, id.toString()))
                .toList();
    }

    /** Every hypothesis the system formed, with event types, articles and statements, for semantic review. */
    private List<Map<String, Object>> hypotheses(JsonNode dataset, Map<String, UUID> ids) {
        var titleByArticle = new LinkedHashMap<UUID, String>();
        dataset.path("articles")
                .forEach(a -> titleByArticle.put(
                        ids.get(a.path("id").asString()),
                        a.path("id").asString() + " " + a.path("title").asString()));
        return db
                .sql("SELECT source_event_id::text AS s, target_event_id::text AS t FROM relation_hypotheses")
                .query((rs, n) -> Map.entry(rs.getString("s"), rs.getString("t")))
                .list()
                .stream()
                .map(pair -> {
                    var row = trace(pair.getKey(), pair.getValue());
                    row.put("sourceType", eventType(pair.getKey()));
                    row.put("targetType", eventType(pair.getValue()));
                    row.put("sourceStatement", statement(pair.getKey()));
                    row.put("targetStatement", statement(pair.getValue()));
                    row.put("sourceArticles", articlesOf(pair.getKey(), titleByArticle));
                    row.put("targetArticles", articlesOf(pair.getValue(), titleByArticle));
                    return (Map<String, Object>) row;
                })
                .toList();
    }

    private String eventType(String eventId) {
        return db.sql("""
                SELECT coalesce(canonical_type, classification_state || ':' || raw_type_label)
                FROM events WHERE id = CAST(:e AS UUID)
                """).param("e", eventId).query(String.class).optional().orElse(null);
    }

    private String statement(String eventId) {
        return db.sql("""
                SELECT m.statement FROM event_mention_assignments a JOIN event_mentions m ON m.id = a.mention_id
                WHERE a.event_id = CAST(:e AS UUID) AND a.active ORDER BY m.created_at LIMIT 1
                """).param("e", eventId).query(String.class).optional().orElse(null);
    }

    private List<String> articlesOf(String eventId, Map<UUID, String> titles) {
        return db.sql("""
                SELECT DISTINCT r.article_id FROM event_mention_assignments a
                JOIN event_mentions m ON m.id = a.mention_id JOIN event_extraction_runs r ON r.id = m.extraction_run_id
                WHERE a.event_id = CAST(:e AS UUID) AND a.active
                """).param("e", eventId).query(UUID.class).list().stream()
                .map(id -> titles.getOrDefault(id, id.toString()))
                .toList();
    }

    private Map<String, Object> stageCounts() {
        var counts = new LinkedHashMap<String, Object>();
        for (var table : List.of(
                "articles",
                "event_extraction_runs",
                "event_mentions",
                "event_relation_claims",
                "events",
                "causal_candidates",
                "causal_analysis_results",
                "relation_hypotheses",
                "causal_decisions",
                "causal_model_reviews",
                "event_relations")) {
            counts.put(table, count("SELECT count(*) FROM " + table));
        }
        counts.put(
                "decisionsByOutcome",
                db.sql("""
                SELECT d.outcome || ':' || d.authority AS k, count(*) AS n FROM relation_hypotheses h
                JOIN causal_decisions d ON d.decision_id = h.latest_decision_id GROUP BY 1 ORDER BY 1
                """)
                        .query((rs, n) -> rs.getString("k") + "=" + rs.getLong("n"))
                        .list());
        counts.put(
                "reviewsByTierOutcome",
                db.sql("""
                SELECT model_tier || ':' || outcome AS k, count(*) AS n FROM causal_model_reviews GROUP BY 1 ORDER BY 1
                """)
                        .query((rs, n) -> rs.getString("k") + "=" + rs.getLong("n"))
                        .list());
        counts.put(
                "analysisConclusions",
                db.sql("""
                SELECT conclusion AS k, count(*) AS n FROM causal_analysis_results GROUP BY 1 ORDER BY 1
                """)
                        .query((rs, n) -> rs.getString("k") + "=" + rs.getLong("n"))
                        .list());
        counts.put(
                "groupStatus",
                db.sql("SELECT status AS k, count(*) AS n FROM causal_target_groups GROUP BY 1")
                        .query((rs, n) -> rs.getString("k") + "=" + rs.getLong("n"))
                        .list());
        return counts;
    }

    /** Terminal work is absent from the runnable backlog, but still blocks a successful technical admission. */
    private Map<String, Object> technicalCompletion() {
        return BenchmarkTechnicalCompletion.read(db);
    }

    /**
     * Diagnostics must never cost a paid run its results: a failing diagnostic query is recorded as an error
     * instead of failing the benchmark.
     */
    /**
     * REL-45: latest search run per stream event — summed funnel counts and the stage that emptied each pool
     * ({@code NOT_EMPTY} when eligible sources remained, {@code NO_FUNNEL} for runs stored before V48).
     */
    private Map<String, Object> searchFunnel(Set<String> eventIds) {
        var result = new LinkedHashMap<String, Object>();
        if (eventIds.isEmpty()) return result;
        var ids = eventIds.stream().map(UUID::fromString).toList();
        var latest = """
                WITH latest AS (
                    SELECT DISTINCT ON (target_event_id) funnel FROM candidate_search_runs
                    WHERE target_event_id IN (:ids) ORDER BY target_event_id, target_generation DESC)
                """;
        result.put(
                "emptiedAt",
                db.sql(latest + """
                SELECT stage || '=' || count(*) FROM (
                    SELECT coalesce(funnel ->> 'emptiedAt',
                                    CASE WHEN funnel = '{}'::jsonb THEN 'NO_FUNNEL' ELSE 'NOT_EMPTY' END) AS stage
                    FROM latest) stages
                GROUP BY stage ORDER BY count(*) DESC
                """).param("ids", ids).query(String.class).list());
        var counts = new TreeMap<String, Long>();
        db.sql(latest + """
                SELECT key, sum(value::bigint) AS total FROM latest, jsonb_each_text(funnel)
                WHERE key <> 'emptiedAt' GROUP BY key
                """)
                .param("ids", ids)
                .query((row, number) -> counts.put(row.getString("key"), row.getLong("total")))
                .list();
        result.put("counts", counts);
        return result;
    }

    /**
     * REL-58: latest decision of every hypothesis split by the candidate channel that selected its pair
     * (ARTICLE_CLAIM, IMPLIED_CLAIM, ANCHOR_GROUP, PROVISIONAL_ANCHOR, PUBLICATION_TIME, ELIGIBLE = entity search).
     * A pair selected by several channels counts once per channel. Precision needs labels (REL-57); this is the
     * outcome and evidence-level mix per channel.
     */
    private Map<String, Map<String, Long>> decisionsByChannel() {
        var result = new TreeMap<String, Map<String, Long>>();
        db.sql("""
                WITH latest_selection AS (
                    SELECT DISTINCT ON (r.source_event_id, r.target_event_id) r.source_event_id, r.target_event_id,
                           r.reason_codes
                    FROM candidate_selection_results r
                    WHERE r.selection_status = 'SELECTED'
                    ORDER BY r.source_event_id, r.target_event_id, r.created_at DESC),
                latest_decision AS (
                    SELECT h.source_event_id, h.target_event_id,
                           d.outcome || ':' || d.authority || ':' || coalesce(d.evidence_level, '-') AS decision
                    FROM relation_hypotheses h JOIN causal_decisions d ON d.decision_id = h.latest_decision_id)
                SELECT code, decision, count(*) AS n
                FROM latest_selection s
                JOIN latest_decision d USING (source_event_id, target_event_id),
                     jsonb_array_elements_text(s.reason_codes) code
                WHERE code IN ('ARTICLE_CLAIM', 'IMPLIED_CLAIM', 'ANCHOR_GROUP', 'PROVISIONAL_ANCHOR',
                               'PUBLICATION_TIME', 'ELIGIBLE')
                GROUP BY code, decision ORDER BY code, decision
                """)
                .query((row, n) -> result.computeIfAbsent(row.getString("code"), ignored -> new TreeMap<>())
                        .put(row.getString("decision"), row.getLong("n")))
                .list();
        return result;
    }

    private static Object diagnostic(Supplier<?> supplier) {
        try {
            return supplier.get();
        } catch (RuntimeException failure) {
            return Map.of(
                    "diagnosticError",
                    failure.getClass().getSimpleName() + ": "
                            + String.valueOf(failure.getMessage())
                                    .lines()
                                    .findFirst()
                                    .orElse(""));
        }
    }

    /** Words that are not entities; flagged for the REL-37 provisional-anchor stoplist. */
    private static final Set<String> GENERIC_NAMES = Set.of(
            "company",
            "the company",
            "companies",
            "firm",
            "the firm",
            "investors",
            "traders",
            "analysts",
            "market",
            "the market",
            "markets",
            "shares",
            "the shares",
            "stock",
            "the stock",
            "stocks",
            "exchange",
            "the exchange",
            "government",
            "regulators",
            "officials",
            "users",
            "customers",
            "it",
            "they");

    /** Entity resolution of each argument of one mention (latest run): status, reasons and top candidates. */
    private List<Map<String, Object>> mentionEntities(UUID mentionId) {
        return db.sql("""
                SELECT r.id, r.role, r.source_name, r.normalized_name, r.status, r.reason_codes::text AS reasons,
                       e.entity_type, e.canonical_name, e.status AS entity_status
                FROM mention_entity_resolution_runs run
                JOIN mention_entity_resolutions r ON r.run_id = run.id
                LEFT JOIN entities e ON e.id = r.selected_entity_id
                WHERE run.mention_id = :mentionId
                  AND run.created_at = (SELECT max(created_at) FROM mention_entity_resolution_runs
                                        WHERE mention_id = :mentionId)
                ORDER BY r.argument_index
                """)
                .param("mentionId", mentionId)
                .query((rs, n) -> {
                    var row = new LinkedHashMap<String, Object>();
                    row.put("role", rs.getString("role"));
                    row.put("name", rs.getString("source_name"));
                    row.put("status", rs.getString("status"));
                    row.put(
                            "entity",
                            rs.getString("canonical_name") == null
                                    ? null
                                    : rs.getString("entity_type") + ":" + rs.getString("canonical_name")
                                            + ("PROVISIONAL".equals(rs.getString("entity_status"))
                                                    ? " (provisional)"
                                                    : ""));
                    var reasons = rs.getString("reasons");
                    row.put("reasons", reasons == null ? null : json.readTree(reasons));
                    row.put("generic", GENERIC_NAMES.contains(rs.getString("normalized_name")));
                    row.put(
                            "candidates",
                            db.sql("""
                            SELECT e.entity_type || ':' || e.canonical_name || ' ' || c.match_kind || ' '
                                   || round(c.confidence::numeric, 2)
                            FROM mention_entity_resolution_candidates c JOIN entities e ON e.id = c.entity_id
                            WHERE c.resolution_id = :id ORDER BY c.rank LIMIT 3
                            """)
                                    .param("id", rs.getObject("id", UUID.class))
                                    .query(String.class)
                                    .list());
                    return (Map<String, Object>) row;
                })
                .list();
    }

    /** Participants of the mentions of one article whose type fits a side of a benchmark pair. */
    private List<Map<String, Object>> sideEntities(UUID articleId, List<String> types) {
        var result = new ArrayList<Map<String, Object>>();
        db
                .sql("""
                SELECT m.id, m.event_type FROM event_extraction_runs r
                JOIN event_mentions m ON m.extraction_run_id = r.id
                WHERE r.article_id = :id ORDER BY r.created_at, m.mention_index
                """)
                .param("id", articleId)
                .query((rs, n) -> new AbstractMap.SimpleImmutableEntry<>(
                        rs.getObject("id", UUID.class), rs.getString("event_type")))
                .list()
                .stream()
                .filter(mention -> types.isEmpty() || types.contains(mention.getValue()))
                .forEach(mention -> mentionEntities(mention.getKey()).forEach(entity -> {
                    var row = new LinkedHashMap<String, Object>(entity);
                    row.put("mentionType", mention.getValue());
                    result.add(row);
                }));
        return result;
    }

    /**
     * REL-34 summary: resolution statuses, most frequent provisional names (generic words flagged) and the
     * confirmed entities that anchor the most events (fan-out).
     */
    private Map<String, Object> entitySummary() {
        var summary = new LinkedHashMap<String, Object>();
        summary.put(
                "resolutionStatus",
                db.sql("""
                SELECT status AS k, count(*) AS n FROM mention_entity_resolutions GROUP BY 1 ORDER BY 1
                """)
                        .query((rs, n) -> rs.getString("k") + "=" + rs.getLong("n"))
                        .list());
        var provisional = db.sql("""
                SELECT normalized_name AS name, count(*) AS n FROM mention_entity_resolutions
                WHERE status = 'PROVISIONAL' GROUP BY 1 ORDER BY 2 DESC, 1
                """)
                .query((rs, n) -> Map.entry(rs.getString("name"), rs.getLong("n")))
                .list();
        var total = provisional.stream().mapToLong(Map.Entry::getValue).sum();
        var generic = provisional.stream()
                .filter(it -> GENERIC_NAMES.contains(it.getKey()))
                .mapToLong(Map.Entry::getValue)
                .sum();
        summary.put("provisionalMentions", total);
        summary.put("provisionalGenericShare", total == 0 ? 0.0 : Math.round(1000.0 * generic / total) / 1000.0);
        summary.put(
                "topProvisionalNames",
                provisional.stream()
                        .limit(20)
                        .map(it -> it.getKey() + "=" + it.getValue()
                                + (GENERIC_NAMES.contains(it.getKey()) ? " (generic)" : ""))
                        .toList());
        summary.put("ambiguous", db.sql("""
                SELECT r.role || ':' || r.source_name FROM mention_entity_resolutions r
                WHERE r.status = 'AMBIGUOUS' ORDER BY 1
                """).query(String.class).list());
        summary.put("topAnchorFanOut", db.sql("""
                SELECT e.entity_type || ':' || e.canonical_name || '=' || count(DISTINCT c.event_id)
                FROM candidate_event_entities c JOIN entities e ON e.id = c.entity_id
                WHERE NOT c.provisional
                GROUP BY e.entity_type, e.canonical_name ORDER BY count(DISTINCT c.event_id) DESC, 1 LIMIT 10
                """).query(String.class).list());
        return summary;
    }

    /** Current candidate policy verdict for a pair, also for pairs that never became candidates. */
    private String eligibility(String source, String target) {
        var s = candidateFacts.find(UUID.fromString(source));
        var t = candidateFacts.find(UUID.fromString(target));
        if (s.isEmpty() || t.isEmpty()) {
            return s.isEmpty() && t.isEmpty() ? "NO_FACTS_BOTH" : s.isEmpty() ? "NO_SOURCE_FACTS" : "NO_TARGET_FACTS";
        }
        var evaluation = rankingPolicy.evaluate(s.get(), t.get());
        return evaluation.eligible() ? "ELIGIBLE" : evaluation.reason();
    }

    /**
     * Spend by stage. Luna analysis and Terra/Sol review tokens are stored; extraction and embedding calls store no
     * tokens, so they are reported as call counts and the remainder of the OpenRouter total.
     */
    private Map<String, Object> stageUsage(Object totalUsd) {
        var usage = new LinkedHashMap<String, Object>();
        usage.put("extractionRuns", count("SELECT count(*) FROM event_extraction_runs"));
        usage.put("embeddedMentions", count("SELECT count(*) FROM event_mention_embeddings"));
        // REL-32: extraction (incl. required-role repair) and embedding tokens as reported by the provider.
        usage.put(
                "extraction",
                db.sql("""
                SELECT coalesce(sum(model_calls), 0) AS calls, coalesce(sum(input_tokens), 0) AS input,
                       coalesce(sum(output_tokens), 0) AS output, coalesce(sum(cached_input_tokens), 0) AS cached,
                       count(*) FILTER (WHERE input_tokens IS NULL) AS unknown
                FROM event_extraction_runs
                """)
                        .query((rs, n) -> Map.of(
                                "calls",
                                rs.getLong("calls"),
                                "inputTokens",
                                rs.getLong("input"),
                                "outputTokens",
                                rs.getLong("output"),
                                "cachedInputTokens",
                                rs.getLong("cached"),
                                "runsWithoutUsage",
                                rs.getLong("unknown")))
                        .single());
        usage.put(
                "embeddings",
                db.sql("""
                SELECT count(*) AS calls, coalesce(sum(input_tokens), 0) AS input,
                       count(*) FILTER (WHERE input_tokens IS NULL) AS unknown
                FROM event_mention_embeddings
                """)
                        .query((rs, n) -> Map.of(
                                "calls",
                                rs.getLong("calls"),
                                "inputTokens",
                                rs.getLong("input"),
                                "callsWithoutUsage",
                                rs.getLong("unknown")))
                        .single());
        usage.put(
                "lunaAnalysis",
                db.sql("""
                SELECT count(*) AS calls, coalesce(sum(input_tokens), 0) AS input, coalesce(sum(output_tokens), 0) AS output
                FROM causal_analysis_attempts
                """)
                        .query((rs, n) -> Map.of(
                                "calls",
                                rs.getLong("calls"),
                                "inputTokens",
                                rs.getLong("input"),
                                "outputTokens",
                                rs.getLong("output")))
                        .single());
        usage.put(
                "reviews",
                db.sql("""
                SELECT model_tier AS tier, count(*) AS calls, coalesce(sum(input_tokens), 0) AS input,
                       coalesce(sum(output_tokens), 0) AS output
                FROM causal_model_review_calls GROUP BY model_tier ORDER BY model_tier
                """)
                        .query((rs, n) -> Map.of(
                                "tier",
                                rs.getString("tier"),
                                "calls",
                                rs.getLong("calls"),
                                "inputTokens",
                                rs.getLong("input"),
                                "outputTokens",
                                rs.getLong("output")))
                        .list());
        usage.put(
                "reviewRouting",
                db.sql("""
                SELECT request.source_event_id::text AS source_id,request.target_event_id::text AS target_id,
                       request.next_tier,request.escalation_reason_codes::text AS reasons,
                       request.previous_review_id::text AS previous_review_id,
                       coalesce(call.status,'NOT_DISPATCHED') AS call_status
                FROM causal_model_review_requests request
                LEFT JOIN causal_model_review_calls call ON call.request_id=request.request_id
                ORDER BY request.requested_at,request.request_id
                """)
                        .query((rs, n) -> {
                            var route = new LinkedHashMap<String, Object>();
                            route.put("pair", rs.getString("source_id") + ">" + rs.getString("target_id"));
                            route.put("tier", rs.getString("next_tier"));
                            route.put("reasons", rs.getString("reasons"));
                            route.put("previousReviewId", rs.getString("previous_review_id"));
                            route.put("callStatus", rs.getString("call_status"));
                            return (Map<String, Object>) Collections.unmodifiableMap(route);
                        })
                        .list());
        usage.put("openRouterUsdTotal", totalUsd);
        usage.put("note", "USD per stage is not stored; tokens per stage are provider-reported (REL-32)");
        return usage;
    }

    private Map<String, Object> semanticOffline(JsonNode dataset, Map<String, UUID> ids) {
        var articleKeys = new HashMap<UUID, String>();
        ids.forEach((key, id) -> articleKeys.put(id, key));
        var vectors = new HashMap<String, List<float[]>>();
        var articlesOfEvent = new HashMap<String, Set<String>>();
        var typeOf = new HashMap<String, String>();
        var timeOf = new HashMap<String, Instant>();
        db.sql("""
                SELECT a.event_id::text AS event_id, e.canonical_type, r.article_id, emb.embedding,
                       coalesce(f.time_start, art.published_at) AS t
                FROM event_mention_embeddings emb
                JOIN event_mentions m ON m.id = emb.mention_id
                JOIN event_extraction_runs r ON r.id = m.extraction_run_id
                JOIN articles art ON art.id = r.article_id
                JOIN event_mention_assignments a ON a.mention_id = m.id AND a.active
                JOIN events e ON e.id = a.event_id
                LEFT JOIN candidate_event_facts f ON f.event_id = a.event_id
                """)
                .query((rs, n) -> {
                    var id = rs.getString("event_id");
                    var array = (Object[]) rs.getArray("embedding").getArray();
                    var vector = new float[array.length];
                    for (var i = 0; i < array.length; i++) vector[i] = ((Number) array[i]).floatValue();
                    vectors.computeIfAbsent(id, k -> new ArrayList<>()).add(vector);
                    var key = articleKeys.get(rs.getObject("article_id", UUID.class));
                    if (key != null)
                        articlesOfEvent
                                .computeIfAbsent(id, k -> new HashSet<>())
                                .add(key);
                    typeOf.put(id, rs.getString("canonical_type"));
                    var t = rs.getTimestamp("t").toInstant();
                    timeOf.merge(id, t, (a, b) -> a.isBefore(b) ? a : b);
                    return id;
                })
                .list();
        var confirmed = new HashMap<String, Set<String>>();
        var assets = new HashMap<String, Set<String>>();
        db.sql("""
                SELECT c.event_id::text AS event_id, e.canonical_name, e.entity_type
                FROM candidate_event_facts f
                JOIN candidate_event_entities c ON c.event_id = f.event_id AND c.event_facts_version = f.event_facts_version
                JOIN entities e ON e.id = c.entity_id
                WHERE NOT c.provisional
                """)
                .query((rs, n) -> {
                    var id = rs.getString("event_id");
                    confirmed.computeIfAbsent(id, k -> new HashSet<>()).add(rs.getString("canonical_name"));
                    if ("ASSET".equals(rs.getString("entity_type"))) {
                        assets.computeIfAbsent(id, k -> new HashSet<>()).add(rs.getString("canonical_name"));
                    }
                    return id;
                })
                .list();
        var points = vectors.entrySet().stream()
                .map(e -> new CausalBenchmarkSemanticEvaluator.EventPoint(
                        e.getKey(),
                        typeOf.get(e.getKey()),
                        timeOf.get(e.getKey()),
                        CausalBenchmarkSemanticEvaluator.meanUnit(e.getValue()),
                        confirmed.getOrDefault(e.getKey(), Set.of()),
                        assets.getOrDefault(e.getKey(), Set.of()),
                        articlesOfEvent.getOrDefault(e.getKey(), Set.of())))
                .toList();
        var specs = new ArrayList<CausalBenchmarkSemanticEvaluator.PairSpec>();
        for (var pair : dataset.path("pairs")) {
            var cause = pair.path("cause").asString();
            var effect = pair.path("effect").asString();
            var label = pair.path("label").asString();
            if ((!"CAUSAL".equals(label) && !"REPORTED".equals(label) && !"SUPPORTED".equals(label))
                    || cause.equals(effect)) continue;
            var negatives = new HashSet<String>();
            for (var other : dataset.path("pairs")) {
                var otherLabel = other.path("label").asString();
                if (("NONE".equals(otherLabel)
                                || "REVERSED".equals(otherLabel)
                                || "COMMON_CAUSE".equals(otherLabel)
                                || "WRONG_BINDING".equals(otherLabel))
                        && effect.equals(other.path("effect").asString())) {
                    negatives.add(other.path("cause").asString());
                }
            }
            var effectEvents = new HashSet<String>();
            endpointMatches(dataset, pair, "effect", ids.get(effect))
                    .events()
                    .forEach(e -> effectEvents.add(e.getKey()));
            var causeEvents = new HashSet<String>();
            endpointMatches(dataset, pair, "cause", ids.get(cause)).events().forEach(e -> causeEvents.add(e.getKey()));
            causeEvents.removeAll(effectEvents);
            specs.add(new CausalBenchmarkSemanticEvaluator.PairSpec(
                    pair.path("id").asString(), effectEvents, causeEvents, negatives));
        }
        var result = new LinkedHashMap<>(CausalBenchmarkSemanticEvaluator.evaluate(points, specs, this::typeAllowed));
        result.put("openEndpointIdentity", openEndpointCoverage(dataset, ids));
        return result;
    }

    private Map<String, Object> openEndpointCoverage(JsonNode dataset, Map<String, UUID> ids) {
        var rows = new ArrayList<Map<String, Object>>();
        var matchedSides = 0;
        var totalSides = 0;
        var categoryCompatibleSides = 0;
        for (var pair : dataset.path("pairs")) {
            var row = new LinkedHashMap<String, Object>();
            row.put("pair", pair.path("id").asString());
            for (var side : List.of("cause", "effect")) {
                totalSides++;
                var key = pair.path(side).asString();
                var match = endpointMatches(dataset, pair, side, ids.get(key));
                if (!match.endpointIds().isEmpty()) matchedSides++;
                if (match.categoryCompatible()) categoryCompatibleSides++;
                row.put(side + "EndpointIds", match.endpointIds());
                row.put(
                        side + "EventIds",
                        match.events().stream().map(Map.Entry::getKey).toList());
                row.put(side + "CategoryCompatible", match.categoryCompatible());
            }
            rows.add(row);
        }
        return Map.of(
                "method",
                "article + grounded statement coverage; category only breaks grounded ties",
                "matchedSides",
                matchedSides + "/" + totalSides,
                "categoryCompatibleSides",
                categoryCompatibleSides + "/" + totalSides,
                "pairs",
                rows);
    }

    private Map<String, Object> exhaustiveCoverage(JsonNode dataset, Map<String, UUID> ids) {
        var endpointStrings = new LinkedHashSet<String>();
        for (var article : dataset.path("articles")) {
            var key = article.path("id").asString();
            endpointStrings.addAll(
                    endpointMatches(dataset, key, ids.get(key), List.of()).endpointIds());
        }
        var endpointIds = endpointStrings.stream()
                .map(CausalBenchmarkLiveIT::coverageEndpointId)
                .distinct()
                .toList();
        var production = new LinkedHashMap<CandidateCoverageReport.Pair, CandidateCoverageReport.State>();
        var endpointSet = Set.copyOf(endpointIds);
        db.sql("""
                SELECT coalesce(source_event_id,source_endpoint_id) AS source_id,
                       coalesce(target_event_id,target_endpoint_id) AS target_id,state
                FROM candidate_open_discovery_results ORDER BY run_id,rank
                """)
                .query((row, number) -> {
                    putCoverage(
                            production,
                            endpointSet,
                            row.getObject("source_id", UUID.class),
                            row.getObject("target_id", UUID.class),
                            CandidateCoverageReport.State.valueOf(row.getString("state")));
                    return number;
                })
                .list();
        db.sql("""
                SELECT coalesce(candidate.source_event_id,candidate.source_endpoint_id) AS source_id,
                       coalesce(candidate.target_event_id,candidate.target_endpoint_id) AS target_id,
                       CASE
                         WHEN EXISTS (SELECT 1 FROM causal_open_hypothesis_assessments assessment
                                      WHERE assessment.hypothesis_id=intake.hypothesis_id) THEN 'ASSESSED'
                         WHEN work.status='BUDGET_BLOCKED' THEN 'BUDGET_BLOCKED'
                         WHEN intake.processing_state='FAILED' OR work.status='FAILED' THEN 'TECHNICAL_BLOCKED'
                         WHEN intake.candidate_id IS NOT NULL THEN 'QUEUED'
                         ELSE 'FOUND_SELECTED'
                       END AS coverage_state
                FROM candidate_open_hypotheses candidate
                LEFT JOIN causal_open_candidate_intake intake ON intake.candidate_id=candidate.candidate_id
                LEFT JOIN LATERAL (
                    SELECT status FROM causal_open_hypothesis_work
                    WHERE hypothesis_id=intake.hypothesis_id ORDER BY hypothesis_version DESC LIMIT 1
                ) work ON TRUE
                ORDER BY candidate.updated_at
                """)
                .query((row, number) -> {
                    putCoverage(
                            production,
                            endpointSet,
                            row.getObject("source_id", UUID.class),
                            row.getObject("target_id", UUID.class),
                            CandidateCoverageReport.State.valueOf(row.getString("coverage_state")));
                    return number;
                })
                .list();
        db.sql("""
                SELECT request.source_event_id,request.target_event_id,current.state
                FROM causal_model_review_scheduling_current current
                JOIN causal_model_review_requests request ON request.request_id=current.request_id
                WHERE current.state IN ('BUDGET_BLOCKED','FAILED')
                ORDER BY current.updated_at
                """)
                .query((row, number) -> {
                    putCoverage(
                            production,
                            endpointSet,
                            row.getObject("source_event_id", UUID.class),
                            row.getObject("target_event_id", UUID.class),
                            "BUDGET_BLOCKED".equals(row.getString("state"))
                                    ? CandidateCoverageReport.State.BUDGET_BLOCKED
                                    : CandidateCoverageReport.State.TECHNICAL_BLOCKED);
                    return number;
                })
                .list();
        db.sql("""
                SELECT source_event_id, target_event_id, selection_status
                FROM candidate_selection_results
                ORDER BY created_at
                """)
                .query((row, number) -> {
                    putCoverage(
                            production,
                            endpointSet,
                            row.getObject("source_event_id", UUID.class),
                            row.getObject("target_event_id", UUID.class),
                            "SELECTED".equals(row.getString("selection_status"))
                                    ? CandidateCoverageReport.State.FOUND_SELECTED
                                    : CandidateCoverageReport.State.FOUND_RANKED_OUT);
                    return number;
                })
                .list();
        db.sql("""
                SELECT pair.source_event_id, target.target_event_id, pair.status
                FROM causal_group_pairs pair
                JOIN causal_target_groups target ON target.group_id = pair.group_id
                ORDER BY target.created_at
                """)
                .query((row, number) -> {
                    var state = switch (row.getString("status")) {
                        case "COMPLETED" -> CandidateCoverageReport.State.ASSESSED;
                        case "FAILED" -> CandidateCoverageReport.State.TECHNICAL_BLOCKED;
                        case "BUDGET_BLOCKED" -> CandidateCoverageReport.State.BUDGET_BLOCKED;
                        case "PENDING" -> CandidateCoverageReport.State.QUEUED;
                        default -> CandidateCoverageReport.State.FOUND_SELECTED;
                    };
                    putCoverage(
                            production,
                            endpointSet,
                            row.getObject("source_event_id", UUID.class),
                            row.getObject("target_event_id", UUID.class),
                            state);
                    return number;
                })
                .list();
        db.sql("SELECT source_event_id, target_event_id FROM causal_analysis_results")
                .query((row, number) -> {
                    putCoverage(
                            production,
                            endpointSet,
                            row.getObject("source_event_id", UUID.class),
                            row.getObject("target_event_id", UUID.class),
                            CandidateCoverageReport.State.ASSESSED);
                    return number;
                })
                .list();
        var report = CandidateCoverageReport.compare(endpointIds, production);
        var counts = new LinkedHashMap<String, Integer>();
        report.counts().forEach((state, count) -> counts.put(state.name(), count));
        var discoveryRuns = db.sql("""
                SELECT run_id,corpus_watermark,audit_limit,selection_limit,minimum_score,
                       considered_count,eligible_count,completion_code
                FROM candidate_open_discovery_runs ORDER BY created_at,run_id
                """)
                .query((row, number) -> Map.<String, Object>of(
                        "runId", row.getObject("run_id", UUID.class),
                        "corpusWatermark", row.getString("corpus_watermark"),
                        "auditLimit", row.getInt("audit_limit"),
                        "selectionLimit", row.getInt("selection_limit"),
                        "minimumScore", row.getDouble("minimum_score"),
                        "consideredCount", row.getInt("considered_count"),
                        "eligibleCount", row.getInt("eligible_count"),
                        "completionCode", row.getString("completion_code")))
                .list();
        return Map.of(
                "endpointCount",
                report.endpointCount(),
                "directedPairCount",
                report.directedPairCount(),
                "counts",
                counts,
                "discoveryRuns",
                discoveryRuns,
                "method",
                "bounded corpus enumeration; absent production rows are derived only");
    }

    private static void putCoverage(
            Map<CandidateCoverageReport.Pair, CandidateCoverageReport.State> production,
            Set<UUID> endpoints,
            UUID source,
            UUID target,
            CandidateCoverageReport.State state) {
        if (source == null
                || target == null
                || source.equals(target)
                || !endpoints.contains(source)
                || !endpoints.contains(target)) return;
        var pair = new CandidateCoverageReport.Pair(source, target);
        production.merge(pair, state, (before, after) -> coverageRank(after) > coverageRank(before) ? after : before);
    }

    private static int coverageRank(CandidateCoverageReport.State state) {
        return switch (state) {
            case NOT_DISCOVERED -> 0;
            case FOUND_RANKED_OUT -> 1;
            case FOUND_SELECTED -> 2;
            case QUEUED -> 3;
            case BUDGET_BLOCKED -> 4;
            case TECHNICAL_BLOCKED -> 5;
            case ASSESSED -> 6;
        };
    }

    private static UUID coverageEndpointId(String value) {
        return UUID.fromString(value.startsWith("mention:") ? value.substring("mention:".length()) : value);
    }

    private EndpointMatches endpointMatches(
            JsonNode dataset, String articleKey, UUID articleId, List<String> optionalTypes) {
        return endpointMatches(dataset, articleKey, articleId, optionalTypes, List.of());
    }

    private EndpointMatches endpointMatches(JsonNode dataset, JsonNode pair, String side, UUID articleId) {
        var articleKey = pair.path(side).asString();
        var equivalentStatements = types(pair.path(side + "EquivalentStatements"));
        return endpointMatches(dataset, articleKey, articleId, types(pair.path(side + "Types")), equivalentStatements);
    }

    private EndpointMatches endpointMatches(
            JsonNode dataset,
            String articleKey,
            UUID articleId,
            List<String> optionalTypes,
            List<String> equivalentStatements) {
        if (articleId == null) return new EndpointMatches(List.of(), List.of(), false);
        var statements = equivalentStatements.isEmpty()
                ? expectedStatements(dataset, articleKey, optionalTypes)
                : List.copyOf(equivalentStatements);
        if (statements.isEmpty()) {
            var legacy = events(articleId, optionalTypes);
            return new EndpointMatches(
                    legacy, legacy.stream().map(Map.Entry::getKey).toList(), true);
        }
        var gold = new CausalBenchmarkEndpointMatcher.Gold(articleId, Set.copyOf(optionalTypes), statements);
        var observed = db.sql("""
                SELECT m.id::text AS mention_id, a.event_id::text AS event_id,
                       COALESCE(e.canonical_type, m.event_type) AS canonical_type,
                       m.raw_type_label, m.statement, m.mention_key
                FROM event_extraction_runs r
                JOIN event_mentions m ON m.extraction_run_id = r.id
                LEFT JOIN event_mention_assignments a ON a.mention_id = m.id AND a.active
                LEFT JOIN events e ON e.id = a.event_id
                WHERE r.article_id = :article
                ORDER BY m.mention_index
                """)
                .param("article", articleId)
                .query((row, number) -> new ObservedEndpoint(
                        new CausalBenchmarkEndpointMatcher.Observed(
                                row.getString("event_id") == null
                                        ? "mention:" + row.getString("mention_id")
                                        : row.getString("event_id"),
                                articleId,
                                row.getString("canonical_type"),
                                row.getString("raw_type_label"),
                                row.getString("statement"),
                                row.getString("mention_key")),
                        row.getString("event_id")))
                .list();
        var endpointIds = new LinkedHashSet<String>();
        var categoryEndpointIds = new LinkedHashSet<String>();
        var events = new LinkedHashMap<String, String>();
        var categoryEvents = new LinkedHashMap<String, String>();
        var categoryCompatible = false;
        for (var endpoint : observed) {
            var match = CausalBenchmarkEndpointMatcher.match(gold, endpoint.observed());
            if (!match.matched()) continue;
            endpointIds.add(endpoint.observed().endpointId());
            categoryCompatible |= match.categoryCompatible();
            if (match.categoryCompatible())
                categoryEndpointIds.add(endpoint.observed().endpointId());
            if (endpoint.eventId() != null) {
                var label = endpoint.observed().canonicalType() == null
                        ? endpoint.observed().rawTypeLabel()
                        : endpoint.observed().canonicalType();
                events.putIfAbsent(endpoint.eventId(), label);
                if (match.categoryCompatible()) categoryEvents.putIfAbsent(endpoint.eventId(), label);
            }
        }
        // Category never creates identity. It only resolves a tie between endpoints that already
        // match the same source-bound statement, keeping a speech wrapper from shadowing its content.
        var resolvedEvents = categoryEvents.isEmpty() ? events : categoryEvents;
        var resolvedEndpointIds = categoryEndpointIds.isEmpty() ? endpointIds : categoryEndpointIds;
        return new EndpointMatches(
                resolvedEvents.entrySet().stream()
                        .map(entry -> (Map.Entry<String, String>)
                                new AbstractMap.SimpleImmutableEntry<>(entry.getKey(), entry.getValue()))
                        .toList(),
                List.copyOf(resolvedEndpointIds),
                categoryCompatible);
    }

    private static List<String> expectedStatements(JsonNode dataset, String articleKey, List<String> optionalTypes) {
        var statements = new ArrayList<String>();
        for (var article : dataset.path("articles")) {
            if (!articleKey.equals(article.path("id").asString())) continue;
            for (var mention : article.path("expectedMentions")) {
                if (optionalTypes.isEmpty()
                        || optionalTypes.contains(mention.path("type").asString())) {
                    statements.add(mention.path("statement").asString());
                }
            }
            if (statements.isEmpty()) {
                article.path("expectedMentions")
                        .forEach(mention ->
                                statements.add(mention.path("statement").asString()));
            }
            break;
        }
        return List.copyOf(statements);
    }

    private record ObservedEndpoint(CausalBenchmarkEndpointMatcher.Observed observed, String eventId) {}

    private record EndpointMatches(
            List<Map.Entry<String, String>> events, List<String> endpointIds, boolean categoryCompatible) {}

    private boolean typeAllowed(String source, String target) {
        try {
            return typePolicy.score(CandidateEventType.valueOf(source), CandidateEventType.valueOf(target)) > 0;
        } catch (IllegalArgumentException | NullPointerException e) {
            return false;
        }
    }

    private Map<BenchmarkCost.PriceKey, BenchmarkCost.Price> frozenPrices;

    private Map<BenchmarkCost.PriceKey, BenchmarkCost.Price> frozenPrices() {
        return BenchmarkCost.parseFrozenPrices(env("CHAINNEWS_BENCHMARK_FROZEN_PRICES", ""));
    }

    private List<BenchmarkCost.PriceKey> expectedPriceKeys() {
        var keys = new LinkedHashSet<BenchmarkCost.PriceKey>();
        addPriceKey(keys, "openrouter", environment.getProperty("chainnews.events.extraction.model"));
        addPriceKey(
                keys,
                environment.getProperty("chainnews.events.embedding.provider"),
                environment.getProperty("chainnews.events.embedding.model"));
        addPriceKey(keys, "openrouter", environment.getProperty("chainnews.causality.standard-model-route"));
        addPriceKey(keys, "openrouter", environment.getProperty("chainnews.causality.sol-model-route"));
        var terra = environment.getProperty("chainnews.causality.terra-model-route");
        if (Boolean.parseBoolean(environment.getProperty("chainnews.causality.terra-routing.enabled", "false"))) {
            if (present(environment.getProperty("chainnews.causality.terra-routing.groq-api-key"))) {
                addPriceKey(keys, "groq", environment.getProperty("chainnews.causality.terra-routing.groq-model"));
            }
            if (present(environment.getProperty("chainnews.causality.terra-routing.cloudflare-account-id"))
                    && present(environment.getProperty("chainnews.causality.terra-routing.cloudflare-api-token"))) {
                addPriceKey(
                        keys,
                        "cloudflare",
                        environment.getProperty("chainnews.causality.terra-routing.cloudflare-model"));
            }
            addPriceKey(
                    keys, "openrouter", environment.getProperty("chainnews.causality.terra-routing.openrouter-model"));
        } else {
            addPriceKey(keys, "openrouter", terra);
        }
        return List.copyOf(keys);
    }

    private static void addPriceKey(Set<BenchmarkCost.PriceKey> keys, String provider, String model) {
        if (present(provider) && present(model)) keys.add(priceKey(provider, model));
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    private Double hypothesisCost(UUID hypothesis) {
        if (frozenPrices == null) return null;
        var calls = new ArrayList<BenchmarkCost.Usage>();
        var terraRouting =
                Boolean.parseBoolean(environment.getProperty("chainnews.causality.terra-routing.enabled", "false"));
        db.sql("""
                SELECT call_id::text AS id, model_tier, lower(model_tier) AS route, model,
                       input_tokens, output_tokens, cached_input_tokens,
                       started_at
                FROM causal_model_review_calls
                WHERE hypothesis_id = :hypothesis
                """)
                .param("hypothesis", hypothesis)
                .query((rs, n) -> {
                    if (!(terraRouting && "TERRA".equals(rs.getString("model_tier")))) {
                        calls.add(usage(rs, "openrouter", rs.getString("model"), rs.getString("route"), false));
                    }
                    return rs.getString("id");
                })
                .list();
        db.sql("""
                SELECT attempt.attempt_id::text AS id, attempt.provider, attempt.provider_model,
                       attempt.input_tokens, attempt.output_tokens,
                       attempt.cached_input_tokens
                FROM causal_provider_route_attempt_events attempt
                JOIN causal_model_review_requests request ON request.request_id = attempt.request_id
                WHERE request.hypothesis_id = :hypothesis AND attempt.event_version = 2
                  AND attempt.status IN ('COMPLETED', 'OUTCOME_UNKNOWN')
                """)
                .param("hypothesis", hypothesis)
                .query((rs, n) ->
                        calls.add(usage(rs, rs.getString("provider"), rs.getString("provider_model"), "terra", false)))
                .list();
        var report = BenchmarkCost.estimate(calls, frozenPrices, "benchmark-prices-v1", null);
        return report.estimatedUsd() == null ? null : report.estimatedUsd().doubleValue();
    }

    private Map<String, Object> benchmarkCost(
            Double before,
            Double after,
            List<UUID> articles,
            CausalBenchmarkFinalPathReviewExecutor.Execution finalPathReview,
            Instant startedAt,
            Instant finishedAt) {
        var queryStage = new CostQueryStage();
        try {
            var queryStartedAt = startedAt.atOffset(ZoneOffset.UTC);
            var queryFinishedAt = finishedAt.atOffset(ZoneOffset.UTC);
            var prices = frozenPrices == null ? frozenPrices() : frozenPrices;
            var calls = new ArrayList<BenchmarkCost.Usage>();
            var providerAttempts = new ArrayList<Map<String, Object>>();
            var terraRouting =
                    Boolean.parseBoolean(environment.getProperty("chainnews.causality.terra-routing.enabled", "false"));
            if (!articles.isEmpty()) {
                queryStage.current = "EXTRACTION";
                db.sql("""
                        SELECT id::text AS id, model, input_tokens, output_tokens, cached_input_tokens
                        FROM event_extraction_runs WHERE article_id IN (:articles)
                          AND created_at >= :started AND created_at <= :finished
                        """)
                        .param("articles", articles)
                        .param("started", queryStartedAt)
                        .param("finished", queryFinishedAt)
                        .query((rs, n) ->
                                calls.add(usage(rs, "openrouter", rs.getString("model"), "extraction", false)))
                        .list();
                queryStage.current = "EMBEDDING";
                db.sql("""
                        SELECT embedding.id::text AS id, embedding.provider, embedding.model, embedding.input_tokens
                        FROM event_mention_embeddings embedding
                        JOIN event_mentions mention ON mention.id = embedding.mention_id
                        JOIN event_extraction_runs run ON run.id = mention.extraction_run_id
                        WHERE run.article_id IN (:articles)
                          AND embedding.created_at >= :started AND embedding.created_at <= :finished
                        """)
                        .param("articles", articles)
                        .param("started", queryStartedAt)
                        .param("finished", queryFinishedAt)
                        .query((rs, n) -> calls.add(new BenchmarkCost.Usage(
                                rs.getString("id"),
                                priceKey(rs.getString("provider"), rs.getString("model")),
                                "embedding",
                                longOrNull(rs, "input_tokens"),
                                null,
                                null,
                                false,
                                false)))
                        .list();
                queryStage.current = "LUNA_ANALYSIS";
                db.sql("""
                        SELECT attempt.attempt_id::text AS id, attempt.status, attempt.input_tokens,
                               attempt.output_tokens, attempt.cached_input_tokens, attempt.provider, attempt.model
                        FROM causal_analysis_attempts attempt
                        WHERE attempt.created_at >= :started AND attempt.created_at <= :finished
                        """)
                        .param("started", queryStartedAt)
                        .param("finished", queryFinishedAt)
                        .query((rs, n) -> calls.add(usage(
                                rs,
                                rs.getString("provider"),
                                rs.getString("model"),
                                "luna",
                                false,
                                analysisOutcome(rs.getString("status")))))
                        .list();
                queryStage.current = "MODEL_REVIEWS";
                db.sql("""
                        SELECT call.call_id::text AS id, call.status, call.attempt_count, call.model_tier,
                               lower(call.model_tier) AS route, call.model, call.input_tokens,
                               call.output_tokens, call.cached_input_tokens
                        FROM causal_model_review_calls call
                        WHERE call.started_at >= :started AND call.started_at <= :finished
                        """)
                        .param("started", queryStartedAt)
                        .param("finished", queryFinishedAt)
                        .query((rs, n) -> {
                            if (!(terraRouting && "TERRA".equals(rs.getString("model_tier")))) {
                                calls.add(usage(
                                        rs,
                                        "openrouter",
                                        rs.getString("model"),
                                        rs.getString("route"),
                                        false,
                                        reviewOutcome(rs.getString("status"))));
                                for (var retry = 1; retry < rs.getInt("attempt_count"); retry++) {
                                    calls.add(BenchmarkCost.Usage.outcomeUnknown(
                                            rs.getString("id") + ":prior-attempt:" + retry,
                                            priceKey("openrouter", rs.getString("model")),
                                            rs.getString("route"),
                                            null,
                                            null,
                                            null));
                                }
                            }
                            return rs.getString("id");
                        })
                        .list();
                queryStage.current = "TERRA_PROVIDER_ROUTES";
                db.sql("""
                        SELECT started.attempt_id::text AS id, started.provider, started.provider_model,
                               started.route_ordinal, coalesce(terminal.status,'OUTCOME_UNKNOWN') AS status,
                               terminal.error_code, terminal.input_tokens, terminal.output_tokens,
                               terminal.cached_input_tokens
                        FROM causal_provider_route_attempt_events started
                        LEFT JOIN causal_provider_route_attempt_events terminal
                          ON terminal.attempt_id=started.attempt_id AND terminal.event_version=2
                        WHERE started.event_version=1
                          AND started.recorded_at >= :started AND started.recorded_at <= :finished
                        """)
                        .param("started", queryStartedAt)
                        .param("finished", queryFinishedAt)
                        .query((rs, n) -> {
                            var terminal = new LinkedHashMap<String, Object>();
                            terminal.put("attemptId", rs.getString("id"));
                            terminal.put("provider", rs.getString("provider"));
                            terminal.put("providerModel", rs.getString("provider_model"));
                            terminal.put("routeOrdinal", rs.getInt("route_ordinal"));
                            terminal.put("status", rs.getString("status"));
                            terminal.put("errorCode", rs.getString("error_code"));
                            providerAttempts.add(terminal);
                            if ("COMPLETED".equals(rs.getString("status"))
                                    || "OUTCOME_UNKNOWN".equals(rs.getString("status"))) {
                                var outcome = "OUTCOME_UNKNOWN".equals(rs.getString("status"))
                                        ? BenchmarkCost.AttemptOutcome.OUTCOME_UNKNOWN
                                        : BenchmarkCost.AttemptOutcome.COMPLETED;
                                calls.add(usage(
                                        rs,
                                        rs.getString("provider"),
                                        rs.getString("provider_model"),
                                        "terra",
                                        false,
                                        outcome));
                            } else if ("FAILED".equals(rs.getString("status"))) {
                                calls.add(usage(
                                        rs,
                                        rs.getString("provider"),
                                        rs.getString("provider_model"),
                                        "terra",
                                        false,
                                        BenchmarkCost.AttemptOutcome.FAILED));
                            }
                            return terminal;
                        })
                        .list();
                queryStage.current = "OPEN_LUNA";
                db.sql("""
                        SELECT assessment.analysis_id::text AS id,
                               assessment.provider_call->>'provider' AS provider,
                               assessment.provider_call->>'model' AS model,
                               (assessment.provider_call->>'inputTokens')::bigint AS input_tokens,
                               (assessment.provider_call->>'outputTokens')::bigint AS output_tokens,
                               (assessment.provider_call->>'cachedInputTokens')::bigint AS cached_input_tokens
                        FROM causal_open_hypothesis_assessments assessment
                        WHERE assessment.provider_call IS NOT NULL
                          AND assessment.completed_at >= :started AND assessment.completed_at <= :finished
                        """)
                        .param("started", queryStartedAt)
                        .param("finished", queryFinishedAt)
                        .query((rs, n) -> calls.add(
                                usage(rs, rs.getString("provider"), rs.getString("model"), "open-luna", false)))
                        .list();
                queryStage.current = "OPEN_MODEL_REVIEWS";
                db.sql("""
                        SELECT review.review_id::text AS id, review.tier, lower(review.tier) AS route,
                               review.input_tokens, review.output_tokens, review.cached_input_tokens
                        FROM causal_open_model_reviews review
                        WHERE review.completed_at >= :started AND review.completed_at <= :finished
                        """)
                        .param("started", queryStartedAt)
                        .param("finished", queryFinishedAt)
                        .query((rs, n) -> calls.add(usage(
                                rs,
                                "openrouter",
                                reviewModel(rs.getString("tier")),
                                "open-" + rs.getString("route"),
                                false)))
                        .list();

                queryStage.current = "REUSED_ANALYSIS";
                db.sql("""
                        SELECT result.analysis_id::text AS id
                        FROM causal_analysis_results result
                        WHERE result.reused_from_analysis_id IS NOT NULL
                          AND result.completed_at >= :started AND result.completed_at <= :finished
                        """)
                        .param("started", queryStartedAt)
                        .param("finished", queryFinishedAt)
                        .query((rs, n) -> calls.add(new BenchmarkCost.Usage(
                                rs.getString("id"),
                                priceKey("reuse", "material-analysis"),
                                "luna",
                                null,
                                null,
                                null,
                                true)))
                        .list();
                queryStage.current = "REUSED_MODEL_REVIEW";
                db.sql("""
                        SELECT key.review_id::text AS id, lower(key.model_tier) AS stage
                        FROM causal_model_review_keys key
                        WHERE key.reused_from_review_id IS NOT NULL
                          AND key.recorded_at >= :started AND key.recorded_at <= :finished
                        """)
                        .param("started", queryStartedAt)
                        .param("finished", queryFinishedAt)
                        .query((rs, n) -> calls.add(new BenchmarkCost.Usage(
                                rs.getString("id"),
                                priceKey("reuse", "material-review"),
                                rs.getString("stage"),
                                null,
                                null,
                                null,
                                true)))
                        .list();
            }
            queryStage.current = "FINAL_PATH";
            for (var call : finalPathReview.calls()) {
                calls.add(new BenchmarkCost.Usage(
                        call.callId(),
                        priceKey(call.provider(), call.model()),
                        "final-path-" + call.role().name().toLowerCase(Locale.ROOT),
                        call.inputTokens(),
                        call.outputTokens(),
                        call.cachedInputTokens(),
                        false));
            }
            for (var result : finalPathReview.results()) {
                if (result.pendingRole() == null) continue;
                var role = result.pendingRole().name();
                calls.add(BenchmarkCost.Usage.outcomeUnknown(
                        "final-path-unknown:" + result.leg().key() + ":" + role,
                        priceKey("openrouter", reviewModel(role)),
                        "final-path-" + role.toLowerCase(Locale.ROOT),
                        null,
                        null,
                        null));
            }
            queryStage.current = "ESTIMATE";
            var delta = before == null || after == null ? null : BigDecimal.valueOf(after - before);
            var report = BenchmarkCost.estimate(calls, prices, "benchmark-prices-v1", delta);
            var row = new LinkedHashMap<String, Object>();
            row.put("costStatus", report.costStatus());
            row.put("pricingVersion", report.pricingVersion());
            row.put("estimatedUsd", report.estimatedUsd());
            row.put("providerDeltaUsd", report.providerDeltaUsd());
            row.put("reconciliationProvider", report.reconciliationProvider());
            row.put("reconciledEstimatedUsd", report.reconciledEstimatedUsd());
            row.put("reconciliationToleranceUsd", report.reconciliationToleranceUsd());
            row.put("discrepancyUsd", report.discrepancyUsd());
            row.put("missingUsage", report.missingUsage());
            row.put("missingPrices", report.missingPrices());
            row.put("estimatedUsdByStage", report.estimatedUsdByStage());
            row.put("attemptsByStage", report.attemptsByStage());
            row.put("attemptsByOutcome", report.attemptsByOutcome());
            row.put("pricing", BenchmarkCost.printablePrices(prices));
            row.put("providerRouteAttempts", List.copyOf(providerAttempts));
            row.put("externalProviderAttemptEvents", providerAttempts.size());
            row.put("persistedEntries", calls.size());
            row.put("freshEntries", report.freshEntries());
            row.put("reusedEntries", report.reusedEntries());
            row.put(
                    "accountingWindow",
                    Map.of(
                            "startedAt",
                            startedAt.toString(),
                            "finishedAt",
                            finishedAt.toString(),
                            "durationMillis",
                            Duration.between(startedAt, finishedAt).toMillis(),
                            "articleCount",
                            articles.size()));
            return row;
        } catch (RuntimeException failed) {
            var failure = new LinkedHashMap<String, Object>();
            failure.put("costStatus", BenchmarkCost.COST_UNVERIFIED);
            failure.put("errorStage", queryStage.current);
            failure.put("error", failed.getClass().getSimpleName());
            Throwable root = failed;
            while (root.getCause() != null && root.getCause() != root) root = root.getCause();
            failure.put("rootError", root.getClass().getSimpleName());
            if (root instanceof SQLException sql && sql.getSQLState() != null) {
                failure.put("sqlState", sql.getSQLState());
            }
            return Map.copyOf(failure);
        }
    }

    private static final class CostQueryStage {
        private String current = "INITIALIZATION";
    }

    private static BenchmarkCost.Usage usage(ResultSet rs, String provider, String model, String stage, boolean reused)
            throws SQLException {
        return usage(rs, provider, model, stage, reused, BenchmarkCost.AttemptOutcome.COMPLETED);
    }

    private static BenchmarkCost.Usage usage(
            ResultSet rs,
            String provider,
            String model,
            String stage,
            boolean reused,
            BenchmarkCost.AttemptOutcome outcome)
            throws SQLException {
        return new BenchmarkCost.Usage(
                rs.getString("id"),
                priceKey(present(provider) ? provider : "unknown", present(model) ? model : "unknown"),
                stage,
                longOrNull(rs, "input_tokens"),
                longOrNull(rs, "output_tokens"),
                longOrNull(rs, "cached_input_tokens"),
                reused,
                true,
                true,
                outcome);
    }

    private static BenchmarkCost.AttemptOutcome analysisOutcome(String status) {
        return switch (status) {
            case "PROVIDER_FAILED" -> BenchmarkCost.AttemptOutcome.FAILED;
            default -> BenchmarkCost.AttemptOutcome.COMPLETED;
        };
    }

    private static BenchmarkCost.AttemptOutcome reviewOutcome(String status) {
        return switch (status) {
            case "FAILED", "STARTED" -> BenchmarkCost.AttemptOutcome.OUTCOME_UNKNOWN;
            default -> BenchmarkCost.AttemptOutcome.COMPLETED;
        };
    }

    private String reviewModel(String tier) {
        return switch (tier) {
            case "TERRA" -> environment.getProperty("chainnews.causality.terra-model-route");
            case "SOL" -> environment.getProperty("chainnews.causality.sol-model-route");
            default -> environment.getProperty("chainnews.causality.standard-model-route");
        };
    }

    private static BenchmarkCost.PriceKey priceKey(String provider, String model) {
        return new BenchmarkCost.PriceKey(provider, model);
    }

    private static Long longOrNull(ResultSet rs, String column) throws SQLException {
        var value = rs.getObject(column);
        return value == null ? null : ((Number) value).longValue();
    }

    private Map<String, Object> tokens() {
        var result = new LinkedHashMap<String, Object>();
        result.put(
                "analysisAttempts",
                db.sql("""
                SELECT count(*) AS calls, coalesce(sum(input_tokens), 0) AS input, coalesce(sum(output_tokens), 0) AS output
                FROM causal_analysis_attempts
                """)
                        .query((rs, n) -> Map.of(
                                "calls",
                                rs.getLong("calls"),
                                "input",
                                rs.getLong("input"),
                                "output",
                                rs.getLong("output")))
                        .single());
        result.put(
                "reviewCalls",
                db.sql("""
                SELECT model_tier AS tier, count(*) AS calls, coalesce(sum(input_tokens), 0) AS input,
                       coalesce(sum(output_tokens), 0) AS output
                FROM causal_model_review_calls GROUP BY model_tier
                """)
                        .query((rs, n) -> rs.getString("tier") + ": calls=" + rs.getLong("calls") + " in="
                                + rs.getLong("input") + " out=" + rs.getLong("output"))
                        .list());
        return result;
    }

    private Map<String, Object> graph() {
        try (var session = neo4j.session()) {
            var result = new LinkedHashMap<String, Object>();
            result.put(
                    "hypothesesByStatus",
                    session.run("""
                    MATCH (h:CausalHypothesis) RETURN coalesce(h.status, 'null') AS s, count(*) AS n ORDER BY s
                    """)
                            .list(r -> r.get("s").asString() + "=" + r.get("n").asLong()));
            result.put(
                    "causalEdges",
                    session.run("MATCH ()-[r:CAUSES|CONTRIBUTES_TO]->() RETURN count(r) AS n")
                            .single()
                            .get("n")
                            .asLong());
            result.put(
                    "events",
                    session.run("MATCH (e:Event) RETURN count(e) AS n")
                            .single()
                            .get("n")
                            .asLong());
            return result;
        } catch (RuntimeException unavailable) {
            return Map.of("error", unavailable.getClass().getSimpleName());
        }
    }

    // ---- helpers -----------------------------------------------------------------------------------------

    private long count(String sql) {
        return db.sql(sql).query(Long.class).single();
    }

    private void mark(String step, Map<String, Object> details) {
        var row = new LinkedHashMap<String, Object>();
        row.put("at", Instant.now().toString());
        row.put("step", step);
        row.putAll(details);
        timeline.add(row);
        System.out.println("BENCHMARK " + row);
    }

    private BenchmarkProviderUsageGuard providerUsageGuard(PaidLimits limits) {
        providerUsageRequestTimeout = Duration.parse(env("CHAINNEWS_BENCHMARK_USAGE_REQUEST_TIMEOUT", "PT5S"));
        return new BenchmarkProviderUsageGuard(
                this::usageProbe,
                duration -> Thread.sleep(duration),
                Integer.parseInt(env("CHAINNEWS_BENCHMARK_USAGE_RETRY_ATTEMPTS", "5")),
                Duration.parse(env("CHAINNEWS_BENCHMARK_USAGE_RETRY_BASE", "PT1S")),
                Duration.parse(env("CHAINNEWS_BENCHMARK_USAGE_RETRY_MAX", "PT8S")),
                Duration.parse(env("CHAINNEWS_BENCHMARK_USAGE_RECHECK_INTERVAL", "PT1M")),
                Clock.systemUTC(),
                () -> {
                    var snapshot = BenchmarkDispatchFence.snapshot();
                    if (!snapshot.usageAccountingComplete()) return null;
                    return BenchmarkProviderUsageGuard.observedTokenCostUpperBound(
                            snapshot.inputTokens(), snapshot.outputTokens(), frozenPrices);
                },
                BigDecimal.valueOf(limits.dispatchStopUsd()));
    }

    private Double usage(String purpose) {
        return usageCheck(purpose, purpose.endsWith("_FINISH")).usageUsd();
    }

    private BenchmarkProviderUsageGuard.Check usageCheck(String purpose) {
        return usageCheck(purpose, false);
    }

    private BenchmarkProviderUsageGuard.Check usageCheck(String purpose, boolean force) {
        var check = providerUsageGuard.check(purpose, force);
        if (check.attempts() > 1 || check.mode() != BenchmarkProviderUsageGuard.Mode.PROVIDER_REPORTED) {
            mark("provider-usage-check", check.report());
        }
        return check;
    }

    private double runSpendUsd(Double providerUsageBefore, Double providerUsageNow) {
        var state = BenchmarkDispatchFence.snapshot();
        if (!state.usageAccountingComplete() && providerUsageBefore == null) {
            return Double.POSITIVE_INFINITY;
        }
        var locallyPriced = BenchmarkProviderUsageGuard.observedTokenCostUpperBound(
                state.inputTokens(), state.outputTokens(), frozenPrices);
        var local = locallyPriced == null ? 0.0 : locallyPriced.doubleValue();
        if (providerUsageBefore == null || providerUsageNow == null) return local;
        return Math.max(local, Math.max(0.0, providerUsageNow - providerUsageBefore));
    }

    private CausalBenchmarkRunGovernor.Decision runDecision(
            String stageReason, Double providerUsageBefore, Double providerUsageNow, double maximumUsd) {
        return CausalBenchmarkRunGovernor.decide(
                stageReason,
                BenchmarkDispatchFence.snapshot().stopReason(),
                runSpendUsd(providerUsageBefore, providerUsageNow),
                maximumUsd);
    }

    /** One OpenRouter account-usage attempt. No response body, credential or exception message is logged. */
    private BenchmarkProviderUsageGuard.ProbeResult usageProbe() {
        var started = System.nanoTime();
        try {
            var key = System.getenv("CHAINNEWS_OPENROUTER_API_KEY");
            if (key == null || key.isBlank()) {
                return BenchmarkProviderUsageGuard.ProbeResult.failure("MISSING_API_KEY", null, elapsedMillis(started));
            }
            var response = http.send(
                    HttpRequest.newBuilder(URI.create(
                                    env("CHAINNEWS_OPENROUTER_BASE_URL", "https://openrouter.ai/api/v1") + "/key"))
                            .header("Authorization", "Bearer " + key)
                            .timeout(providerUsageRequestTimeout)
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return BenchmarkProviderUsageGuard.ProbeResult.failure(
                        "HTTP_" + response.statusCode(), response.statusCode(), elapsedMillis(started));
            }
            var usage = json.readTree(response.body()).path("data").path("usage");
            return usage.isNumber()
                    ? BenchmarkProviderUsageGuard.ProbeResult.success(usage.asDouble(), elapsedMillis(started))
                    : BenchmarkProviderUsageGuard.ProbeResult.failure(
                            "INVALID_USAGE_RESPONSE", response.statusCode(), elapsedMillis(started));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return BenchmarkProviderUsageGuard.ProbeResult.failure(
                    "InterruptedException", null, elapsedMillis(started));
        } catch (Exception unavailable) {
            return BenchmarkProviderUsageGuard.ProbeResult.failure(
                    unavailable.getClass().getSimpleName(), null, elapsedMillis(started));
        }
    }

    private static long elapsedMillis(long startedNanos) {
        return Duration.ofNanos(Math.max(0, System.nanoTime() - startedNanos)).toMillis();
    }

    private Path requiredPath(String name) {
        var value = env(name, "");
        if (value.isBlank()) throw new IllegalStateException(name + " is required before a paid live benchmark");
        return Path.of(value);
    }

    private Path rel143ManifestPath(Path datasetPath) {
        var value = env("CHAINNEWS_BENCHMARK_FREEZE_MANIFEST", "");
        return value.isBlank() ? CausalBenchmarkRel143Freeze.defaultManifest(datasetPath) : Path.of(value);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private enum BenchmarkScope {
        DIAGNOSTIC,
        FULL;

        static BenchmarkScope parse(String value) {
            try {
                return valueOf(value.strip().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException unknown) {
                throw new IllegalArgumentException("CHAINNEWS_BENCHMARK_SCOPE must be DIAGNOSTIC or FULL");
            }
        }
    }

    private record PreparationOutcome(
            boolean ready, String reason, List<Map<String, Object>> reached, Map<String, Object> finalSnapshot) {
        PreparationOutcome {
            reached = List.copyOf(reached);
            finalSnapshot = Map.copyOf(finalSnapshot);
        }

        Map<String, Object> report() {
            return Map.of(
                    "ready",
                    ready,
                    "reason",
                    reason,
                    "reached",
                    reached,
                    "finalSnapshot",
                    finalSnapshot,
                    "excludedPaidBacklogStages",
                    List.of("LEGACY_ANALYSIS", "LEGACY_REVIEW", "REVIEW_APPLICATION", "OPEN_ANALYSIS", "OPEN_REVIEW"));
        }
    }

    private record PreparationSnapshot(
            long extractedArticles,
            long failedExtractions,
            CausalBenchmarkPreparationGate.MentionReadiness mentionReadiness,
            long pendingReconciliations,
            long propositions,
            long currentBindings,
            long pendingOpenHydrations,
            long failedOpenHydrations,
            long failedImpactSignatures,
            long preparatoryRunnable,
            long preparatoryLeased,
            Map<String, BenchmarkActivity.StageSnapshot> activityStages) {
        long mentions() {
            return mentionReadiness.mentions();
        }

        long currentClassifications() {
            return mentionReadiness.currentClassifications();
        }

        long technicalBlockedMentions() {
            return mentionReadiness.technicalBlockedMentions();
        }

        String stabilityKey() {
            return String.join(
                    "/",
                    Long.toString(extractedArticles),
                    Long.toString(mentions()),
                    Long.toString(currentClassifications()),
                    Long.toString(mentionReadiness.currentEmbeddings()),
                    Long.toString(mentionReadiness.assignedMentions()),
                    Long.toString(mentionReadiness.unassignedMentions()),
                    Long.toString(mentionReadiness.retainedMentions()),
                    Long.toString(mentionReadiness.technicalBlockedMentions()),
                    Long.toString(pendingReconciliations),
                    Long.toString(propositions),
                    Long.toString(currentBindings),
                    Long.toString(pendingOpenHydrations),
                    Long.toString(failedImpactSignatures),
                    Long.toString(preparatoryRunnable),
                    Long.toString(preparatoryLeased));
        }

        Map<String, Object> report() {
            var report = new LinkedHashMap<String, Object>();
            report.put("extractedArticles", extractedArticles);
            report.put("failedExtractions", failedExtractions);
            report.put("mentions", mentions());
            report.put("currentClassifications", currentClassifications());
            report.put("currentEmbeddings", mentionReadiness.currentEmbeddings());
            report.put("activeAssignments", mentionReadiness.assignedMentions());
            report.put("assignedMentions", mentionReadiness.assignedMentions());
            report.put("unassignedMentions", mentionReadiness.unassignedMentions());
            report.put("retainedMentions", mentionReadiness.retainedMentions());
            report.put("technicalBlockedMentions", mentionReadiness.technicalBlockedMentions());
            report.put("terminalMentions", mentionReadiness.terminalMentions());
            report.put("pendingReconciliations", pendingReconciliations);
            report.put("propositions", propositions);
            report.put("currentBindings", currentBindings);
            report.put("pendingOpenHydrations", pendingOpenHydrations);
            report.put("failedOpenHydrations", failedOpenHydrations);
            report.put("failedImpactSignatures", failedImpactSignatures);
            report.put("preparatoryRunnable", preparatoryRunnable);
            report.put("preparatoryLeased", preparatoryLeased);
            report.put("activityStages", activityStages);
            return Map.copyOf(report);
        }
    }

    private record CandidateManifest(
            String version,
            String hash,
            Set<String> pairKeys,
            Set<String> semanticPairKeys,
            Map<String, BenchmarkDispatchFence.PairChannel> pairChannels,
            List<Map<String, Object>> rows) {
        CandidateManifest {
            pairKeys = Set.copyOf(pairKeys);
            semanticPairKeys = Set.copyOf(semanticPairKeys);
            pairChannels = Map.copyOf(pairChannels);
            rows = List.copyOf(rows);
        }

        Map<String, Object> fileReport() {
            return Map.of(
                    "version",
                    version,
                    "hash",
                    hash,
                    "pairKeys",
                    pairKeys,
                    "semanticPairKeys",
                    semanticPairKeys,
                    "pairChannels",
                    pairChannels,
                    "rows",
                    rows);
        }
    }

    private record FinalPathRun(
            CausalBenchmarkFinalPathAudit audit,
            List<Map<String, Object>> pairRows,
            CausalBenchmarkFinalPathReviewExecutor.Execution execution,
            List<Map<String, Object>> roundReports,
            String stopReason) {
        private FinalPathRun {
            pairRows = List.copyOf(pairRows);
            roundReports = List.copyOf(roundReports);
        }
    }

    private static String env(String name, String fallback) {
        var value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
