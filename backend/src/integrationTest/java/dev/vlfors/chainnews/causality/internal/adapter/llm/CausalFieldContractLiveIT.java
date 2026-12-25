package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.causality.internal.application.analysis.FinalAdjudicationContract;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Opt-in paid diagnostic for the final Terra/Sol field contract only. */
@EnabledIfEnvironmentVariable(named = "CHAINNEWS_RUN_CAUSAL_FIELD_CONTRACT_LIVE", matches = "(?i)true")
class CausalFieldContractLiveIT {
    private static final int HARD_CALL_LIMIT = 10;
    private static final int MAX_OUTPUT_TOKENS = 2_000;
    private static final String DEFAULT_MODEL = "openai/gpt-5.6-luna";
    private static final String DEFAULT_BASE_URL = "https://openrouter.ai/api/v1";
    private static final UUID SOURCE = UUID.fromString("10000000-0000-0000-0000-000000000101");
    private static final UUID TARGET = UUID.fromString("10000000-0000-0000-0000-000000000102");
    private static final String SOURCE_EVIDENCE = "a".repeat(64);
    private static final String RELATION_EVIDENCE = "b".repeat(64);
    private static final String TARGET_EVIDENCE = "c".repeat(64);

    private final ObjectMapper json =
            JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    @Test
    void validatesAtMostTenPaidReviewResponsesAgainstTheReleasedContract() throws Exception {
        var requestedCalls = Integer.parseInt(env("CHAINNEWS_FIELD_CONTRACT_MAX_CALLS", "10"));
        if (requestedCalls < 1 || requestedCalls > HARD_CALL_LIMIT) {
            throw new IllegalArgumentException("CHAINNEWS_FIELD_CONTRACT_MAX_CALLS must be between 1 and 10");
        }
        var minimumPassPercent = Integer.parseInt(env("CHAINNEWS_FIELD_CONTRACT_MIN_PASS_PERCENT", "100"));
        if (minimumPassPercent < 1 || minimumPassPercent > 100) {
            throw new IllegalArgumentException("CHAINNEWS_FIELD_CONTRACT_MIN_PASS_PERCENT must be between 1 and 100");
        }
        var minimumValidResponses = (requestedCalls * minimumPassPercent + 99) / 100;
        var tier = env("CHAINNEWS_FIELD_CONTRACT_TIER", "TERRA").toUpperCase(Locale.ROOT);
        if (!tier.equals("TERRA") && !tier.equals("SOL")) {
            throw new IllegalArgumentException("CHAINNEWS_FIELD_CONTRACT_TIER must be TERRA or SOL");
        }
        var model = env("CHAINNEWS_BENCHMARK_LUNA_MODEL", DEFAULT_MODEL);
        var provider = provider(model);
        var resources = CausalModelReviewResources.loadFinal();
        var decoder = new FinalAdjudicationDecoder(json);
        var rows = new ArrayList<LinkedHashMap<String, Object>>();
        var prompt = new Prompt(List.of(
                new SystemMessage(resources.system() + "\n\n" + resources.schema()),
                new UserMessage(requestPayload(tier))));
        var catalog = List.of(
                new FinalAdjudicationContract.CitedEvidence(SOURCE_EVIDENCE, null, null),
                new FinalAdjudicationContract.CitedEvidence(RELATION_EVIDENCE, SOURCE, TARGET),
                new FinalAdjudicationContract.CitedEvidence(TARGET_EVIDENCE, null, null));
        int attempted = 0;
        int valid = 0;
        long inputTokens = 0;
        long outputTokens = 0;
        String providerFailure = null;

        for (int index = 1; index <= requestedCalls; index++) {
            attempted++;
            var row = new LinkedHashMap<String, Object>();
            row.put("attempt", index);
            try {
                var response = provider.call(prompt);
                var raw = response.getResult().getOutput().getText();
                var usage = response.getMetadata() == null
                        ? null
                        : response.getMetadata().getUsage();
                if (usage != null) {
                    inputTokens += value(usage.getPromptTokens());
                    outputTokens += value(usage.getCompletionTokens());
                }
                row.put("response", raw);
                try {
                    var verdict = decoder.decode(raw);
                    FinalAdjudicationContract.check(verdict.finalAdjudication(), SOURCE, TARGET, catalog);
                    row.put("valid", true);
                    row.put("outcome", verdict.outcome().name());
                    row.put(
                            "relationType",
                            verdict.relationType() == null
                                    ? null
                                    : verdict.relationType().name());
                    valid++;
                } catch (RuntimeException contractFailure) {
                    row.put("valid", false);
                    row.put("contractFailure", safeFailure(contractFailure));
                }
            } catch (RuntimeException transportFailure) {
                providerFailure = safeFailure(transportFailure);
                row.put("valid", false);
                row.put("providerFailure", providerFailure);
                rows.add(row);
                break;
            }
            rows.add(row);
        }

        var report = new LinkedHashMap<String, Object>();
        report.put("createdAt", Instant.now().toString());
        report.put("tier", tier);
        report.put("model", model);
        report.put("promptVersion", resources.promptVersion());
        report.put("schemaVersion", resources.schemaVersion());
        report.put("hardCallLimit", HARD_CALL_LIMIT);
        report.put("maxOutputTokensPerCall", MAX_OUTPUT_TOKENS);
        report.put("requestedCalls", requestedCalls);
        report.put("minimumPassPercent", minimumPassPercent);
        report.put("minimumValidResponses", minimumValidResponses);
        report.put("attemptedCalls", attempted);
        report.put("validResponses", valid);
        report.put("inputTokens", inputTokens);
        report.put("outputTokens", outputTokens);
        report.put("providerFailure", providerFailure);
        report.put("rows", rows);
        var defaultReport =
                Path.of("build", "benchmark-field-contract-live", tier.toLowerCase(Locale.ROOT) + "-results.json");
        var reportPath = Path.of(env("CHAINNEWS_FIELD_CONTRACT_REPORT", defaultReport.toString()));
        Files.createDirectories(reportPath.toAbsolutePath().getParent());
        Files.writeString(reportPath, json.writeValueAsString(report));
        System.out.println("FIELD CONTRACT LIVE REPORT: " + reportPath.toAbsolutePath());

        assertThat(attempted).isLessThanOrEqualTo(HARD_CALL_LIMIT);
        assertThat(providerFailure).isNull();
        assertThat(valid).isGreaterThanOrEqualTo(minimumValidResponses);
        assertThat(attempted).isEqualTo(requestedCalls);
    }

    private OpenAiChatModel provider(String model) {
        var options = OpenAiChatOptions.builder()
                .baseUrl(env("CHAINNEWS_OPENROUTER_BASE_URL", DEFAULT_BASE_URL))
                .apiKey(required("CHAINNEWS_OPENROUTER_API_KEY"))
                .model(model)
                .temperature(0.0)
                .maxTokens(MAX_OUTPUT_TOKENS)
                .timeout(Duration.ofSeconds(90))
                .maxRetries(0)
                .responseFormat(OpenAiChatModel.ResponseFormat.builder()
                        .type(OpenAiChatModel.ResponseFormat.Type.JSON_OBJECT)
                        .build())
                .build();
        return OpenAiChatModel.builder().options(options).build();
    }

    private String requestPayload(String tier) throws Exception {
        var source = new LinkedHashMap<String, Object>();
        source.put("endpointId", SOURCE);
        source.put("statement", "A tsunami damaged two Tokyo freight terminals on November 2, 2026.");
        var target = new LinkedHashMap<String, Object>();
        target.put("endpointId", TARGET);
        target.put("statement", "Tokyo construction steel and cement prices rose 14 percent on November 4, 2026.");
        var hypothesis = new LinkedHashMap<String, Object>();
        hypothesis.put("source", source);
        hypothesis.put("target", target);
        hypothesis.put("proposition", "The tsunami contributed to the construction material price increase.");
        var dossier = new LinkedHashMap<String, Object>();
        dossier.put("hypothesis", hypothesis);
        dossier.put(
                "evidenceCatalog",
                List.of(
                        evidence(
                                SOURCE_EVIDENCE,
                                null,
                                null,
                                SOURCE,
                                "A tsunami damaged two Tokyo freight terminals and more than 12,000 buildings."),
                        evidence(
                                RELATION_EVIDENCE,
                                SOURCE,
                                TARGET,
                                null,
                                "Damage at the terminals delayed steel and cement deliveries while rebuilding orders doubled."),
                        evidence(
                                TARGET_EVIDENCE,
                                null,
                                null,
                                TARGET,
                                "Construction steel and cement prices rose 14 percent as inventories reached a ten-year low.")));
        var payload = new LinkedHashMap<String, Object>();
        payload.put("tier", tier);
        payload.put("dossier", dossier);
        if (tier.equals("SOL")) {
            payload.put(
                    "deterministicVerification",
                    Map.of(
                            "assessmentConclusion",
                            "SUPPORTED",
                            "evidenceContractValid",
                            true,
                            "inputCurrent",
                            true,
                            "publishable",
                            true,
                            "publicationReason",
                            "SUPPORTED_CURRENT_INPUT",
                            "reasonCodes",
                            List.of("MECHANISM_GROUNDED")));
            payload.put(
                    "lunaAssessment",
                    Map.of(
                            "recommendedRelationType", "CONTRIBUTES_TO",
                            "conclusion", "SUPPORTED",
                            "reasonCodes", List.of("MECHANISM_GROUNDED"),
                            "confidence", 0.82,
                            "rationale", "The ordered case evidence supports the complete mechanism."));
            payload.put("terraReview", unresolvedTerraReview());
        }
        return json.writeValueAsString(payload);
    }

    private static LinkedHashMap<String, Object> unresolvedTerraReview() {
        var finalAdjudication = new LinkedHashMap<String, Object>();
        finalAdjudication.put("outcome", "LLM_UNRESOLVED");
        finalAdjudication.put("relationType", null);
        finalAdjudication.put("evidenceLevel", "HYPOTHESIZED");
        finalAdjudication.put("direction", "FORWARD");
        finalAdjudication.put("directionEvidenceIds", List.of(SOURCE_EVIDENCE, TARGET_EVIDENCE));
        finalAdjudication.put("caseEvidenceIds", List.of(SOURCE_EVIDENCE, TARGET_EVIDENCE));
        finalAdjudication.put("counterEvidenceIds", List.of());
        finalAdjudication.put(
                "mechanismSteps",
                List.of(Map.of(
                        "description", "The mechanism was considered incomplete.",
                        "supportBasis", "BACKGROUND_KNOWLEDGE",
                        "evidenceIds", List.of(SOURCE_EVIDENCE, TARGET_EVIDENCE))));
        finalAdjudication.put("alternatives", List.of());
        finalAdjudication.put("temporalAssessment", "COMPATIBLE");
        finalAdjudication.put("temporalEvidenceIds", List.of(SOURCE_EVIDENCE, TARGET_EVIDENCE));
        finalAdjudication.put("rationale", "The prior reviewer did not ground the intermediate mechanism.");
        var review = new LinkedHashMap<String, Object>();
        review.put("outcome", "LLM_UNRESOLVED");
        review.put("relationType", null);
        review.put("confidence", 0.55);
        review.put("reasonCodes", List.of("INCOMPLETE_MECHANISM"));
        review.put("evidenceIds", List.of(SOURCE_EVIDENCE, TARGET_EVIDENCE));
        review.put("temporalBasis", "COMPATIBLE");
        review.put("mechanismStatus", "PARTIALLY_GROUNDED");
        review.put("alternativeCauseAssessment", "UNKNOWN");
        review.put("rationale", "The prior reviewer did not ground the intermediate mechanism.");
        review.put("finalAdjudication", finalAdjudication);
        return review;
    }

    private static LinkedHashMap<String, Object> evidence(
            String id, UUID cause, UUID effect, UUID endpoint, String statement) {
        var result = new LinkedHashMap<String, Object>();
        result.put("evidenceId", id);
        result.put("causeEndpointId", cause);
        result.put("effectEndpointId", effect);
        result.put("endpointId", endpoint);
        result.put("statement", statement);
        result.put("kind", cause == null ? "MENTION" : "RELATION_CLAIM");
        return result;
    }

    private static int value(Integer value) {
        return value == null ? 0 : value;
    }

    private static String safeFailure(RuntimeException failure) {
        var message = failure.getMessage();
        return failure.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message);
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
}
