package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisDetail;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewRequest;
import dev.vlfors.chainnews.causality.internal.application.analysis.PendingModelReview;
import dev.vlfors.chainnews.causality.internal.application.analysis.ReviewSchemaException;
import dev.vlfors.chainnews.causality.internal.application.analysis.SemanticContractException;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewCallStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class LlmCausalModelAdjudicatorRepairTest {
    private static final String OUTSIDE_CATALOG = """
            {"outcome":"LLM_ACCEPT","relationType":"CONTRIBUTES_TO","evidenceLevel":"REPORTED",
            "direction":"FORWARD","directionEvidenceIds":["invented"],"caseEvidenceIds":["invented"],
            "counterEvidenceIds":[],"mechanismSteps":[{"description":"presented link","supportBasis":"CASE_EVIDENCE","evidenceIds":["invented"]}],
            "alternatives":[],"temporalAssessment":"COMPATIBLE","temporalEvidenceIds":[],
            "confidence":0.8,"reasonCodes":["REPORTED_LINK"],"rationale":"Cited an id outside the catalog."}
            """;
    private static final String BACKGROUND_ACCEPT = """
            {"outcome":"LLM_ACCEPT","relationType":"CONTRIBUTES_TO","evidenceLevel":"SUPPORTED",
            "direction":"FORWARD","directionEvidenceIds":["case-1"],"caseEvidenceIds":[],
            "counterEvidenceIds":[],"mechanismSteps":[{"description":"general channel","supportBasis":"BACKGROUND_KNOWLEDGE","evidenceIds":["case-1"]}],
            "alternatives":[],"temporalAssessment":"COMPATIBLE","temporalEvidenceIds":[],
            "confidence":0.8,"reasonCodes":["BACKGROUND"],"rationale":"Background treated as support."}
            """;
    private static final String REVERSED_CLAIM_DIRECTION = """
            {"outcome":"LLM_UNRESOLVED","relationType":null,"evidenceLevel":"REPORTED",
            "direction":"REVERSE","directionEvidenceIds":["case-1"],"caseEvidenceIds":["case-1"],
            "counterEvidenceIds":[],"mechanismSteps":[{"description":"reported link","supportBasis":"CASE_EVIDENCE","evidenceIds":["case-1"]}],
            "alternatives":[],"temporalAssessment":"COMPATIBLE","temporalEvidenceIds":[],
            "confidence":0.4,"reasonCodes":["DIRECTION_CHECK"],"rationale":"The cited claim was bound in reverse."}
            """;
    private static final String FORWARD_CLAIM_DIRECTION = REVERSED_CLAIM_DIRECTION
            .replace("\"direction\":\"REVERSE\"", "\"direction\":\"FORWARD\"")
            .replace("bound in reverse", "bound forward");
    private static final String VALID = """
            {"outcome":"LLM_UNRESOLVED","relationType":null,"evidenceLevel":"HYPOTHESIZED",
            "direction":"UNRESOLVED","directionEvidenceIds":["evidence"],"caseEvidenceIds":["evidence"],
            "counterEvidenceIds":[],"mechanismSteps":[],"alternatives":[],
            "temporalAssessment":"UNRESOLVED","temporalEvidenceIds":[],
            "confidence":0.2,"reasonCodes":["INSUFFICIENT_EVIDENCE"],
            "rationale":"Same verdict, valid schema."}
            """;

    @Test
    void oneInvalidResponseIsRepairedOnceAndASecondInvalidResponseStaysBlocked() {
        var calls = new MemoryCalls();
        var chat = new ScriptedChat(true);
        var adjudicator = adjudicator(chat, calls);
        var request = request();

        var verdict = adjudicator.adjudicate(request, null);

        assertThat(verdict.outcome().name()).isEqualTo("LLM_UNRESOLVED");
        assertThat(chat.calls).isEqualTo(2);
        assertThat(chat.sawRepair).isTrue();
        assertThat(calls.prompts)
                .contains(
                        "causal-adjudication-prompt-v10-field-contract",
                        "causal-adjudication-prompt-v10-field-contract+repair-v2");
        assertThat(calls.row("causal-adjudication-prompt-v10-field-contract")).satisfies(row -> {
            assertThat(row.input).isEqualTo(11);
            assertThat(row.output).isEqualTo(7);
        });
        assertThat(calls.row("causal-adjudication-prompt-v10-field-contract+repair-v2"))
                .satisfies(row -> {
                    assertThat(row.input).isEqualTo(20);
                    assertThat(row.output).isEqualTo(9);
                });

        chat.calls = 0;
        var again = adjudicator.adjudicate(request, null);
        assertThat(again.outcome().name()).isEqualTo("LLM_UNRESOLVED");
        assertThat(chat.calls).isZero();
    }

    @Test
    void emptyEvidenceIsRepairedOnceFromDossierIdentifiers() {
        var calls = new MemoryCalls();
        var chat = new EmptyEvidenceChat();
        var adjudicator = adjudicator(chat, calls);
        var analysis = analysis("case-1");

        var verdict = adjudicator.adjudicate(request(), analysis);

        assertThat(verdict.evidenceIds()).containsExactly("case-1", "case-1");
        assertThat(chat.calls).isEqualTo(2);
        assertThat(chat.repairUser).contains("case-1").doesNotContain("SECRET-BODY");
        assertThat(chat.repairSystem)
                .contains("Do not reconsider the decision.")
                .contains("Return the same verdict using the required JSON schema.")
                .contains("Evidence arrays must not all be empty")
                .contains("case-1")
                .doesNotContain("SECRET-BODY");
        assertThat(calls.prompts).contains("causal-adjudication-prompt-v10-field-contract+repair-v2");

        chat.calls = 0;
        var again = adjudicator.adjudicate(request(), analysis);
        assertThat(again.evidenceIds()).containsExactly("case-1", "case-1");
        assertThat(chat.calls).isZero();
    }

    @Test
    void anIdOutsideTheCatalogIsRepairedOnceAndIsNotPromotedToAccept() {
        var calls = new MemoryCalls();
        var chat = new SemanticChat(OUTSIDE_CATALOG, VALID.replace("\"evidence\"", "\"case-1\""), true);
        var adjudicator = adjudicator(chat, calls);
        var analysis = analysis("case-1");

        var verdict = adjudicator.adjudicate(request(), analysis);

        assertThat(verdict.outcome().name()).isEqualTo("LLM_UNRESOLVED");
        assertThat(verdict.finalAdjudication().evidenceLevel().name()).isEqualTo("HYPOTHESIZED");
        assertThat(verdict.evidenceIds()).containsExactly("case-1", "case-1");
        assertThat(chat.calls).isEqualTo(2);
        assertThat(chat.repairSystem)
                .contains("Repair the evidence contract")
                .contains("Do not make another attempt to establish causality.")
                .contains("case-1")
                .contains("invented")
                .contains("Never promote missing support to LLM_ACCEPT")
                .contains("LLM_UNRESOLVED")
                .doesNotContain("SECRET-BODY");
        assertThat(chat.repairUser).contains("invented").contains("case-1").doesNotContain("SECRET-BODY");
        assertThat(calls.prompts)
                .contains("causal-adjudication-prompt-v10-field-contract+semantic-v1")
                .doesNotContain("causal-adjudication-prompt-v10-field-contract+repair-v2");
        var fingerprint = CausalFingerprint.sha256("case-1");
        var audit = JsonMapper.builder().build().readTree(calls.audit);
        assertThat(audit.propertyNames())
                .containsExactly("invalidEvidenceIds", "catalogFingerprint", "allowedEvidenceCount");
        assertThat(audit.get("invalidEvidenceIds"))
                .extracting(node -> node.asString())
                .containsExactly("invented");
        assertThat(audit.get("catalogFingerprint").asString()).isEqualTo(fingerprint);
        assertThat(audit.get("allowedEvidenceCount").asInt()).isEqualTo(1);
        assertThat(calls.audit).doesNotContain("SECRET-BODY");

        chat.calls = 0;
        var again = adjudicator.adjudicate(request(), analysis);
        assertThat(again.outcome().name()).isEqualTo("LLM_UNRESOLVED");
        assertThat(chat.calls).isZero();
    }

    @Test
    void backgroundKnowledgeAboveHypothesizedIsLoweredOnceAndStaysUnresolved() {
        var calls = new MemoryCalls();
        var chat = new SemanticChat(BACKGROUND_ACCEPT, VALID.replace("\"evidence\"", "\"case-1\""), true);
        var adjudicator = adjudicator(chat, calls);

        var verdict = adjudicator.adjudicate(request(), analysis("case-1"));

        assertThat(verdict.outcome().name()).isEqualTo("LLM_UNRESOLVED");
        assertThat(verdict.finalAdjudication().evidenceLevel().name()).isEqualTo("HYPOTHESIZED");
        assertThat(chat.calls).isEqualTo(2);
        assertThat(chat.repairSystem)
                .contains("background knowledge without case evidence")
                .contains("lower evidenceLevel to HYPOTHESIZED")
                .contains("outcome to LLM_UNRESOLVED")
                .doesNotContain("SECRET-BODY");
        assertThat(chat.repairUser).doesNotContain("SECRET-BODY");
        var audit = JsonMapper.builder().build().readTree(calls.audit);
        assertThat(audit.get("invalidEvidenceIds")).isEmpty();
        assertThat(audit.get("catalogFingerprint").asString()).isEqualTo(CausalFingerprint.sha256("case-1"));
        assertThat(audit.get("allowedEvidenceCount").asInt()).isEqualTo(1);
        assertThat(calls.prompts).contains("causal-adjudication-prompt-v10-field-contract+semantic-v1");

        chat.calls = 0;
        assertThat(adjudicator
                        .adjudicate(request(), analysis("case-1"))
                        .outcome()
                        .name())
                .isEqualTo("LLM_UNRESOLVED");
        assertThat(chat.calls).isZero();
    }

    @Test
    void repeatedBackgroundViolationIsSafelyDowngradedWithoutATechnicalBlock() {
        var calls = new MemoryCalls();
        var chat = new SemanticChat(BACKGROUND_ACCEPT, BACKGROUND_ACCEPT, true);
        var adjudicator = adjudicator(chat, calls);

        var verdict = adjudicator.adjudicate(request(), analysis("case-1"));

        assertThat(verdict.outcome()).isEqualTo(CausalModelReviewOutcome.LLM_UNRESOLVED);
        assertThat(verdict.relationType()).isNull();
        assertThat(verdict.finalAdjudication().evidenceLevel().name()).isEqualTo("HYPOTHESIZED");
        assertThat(verdict.finalAdjudication().direction().name()).isEqualTo("UNRESOLVED");
        assertThat(verdict.reasonCodes()).contains("SAFE_SEMANTIC_DOWNGRADE");
        assertThat(verdict.evidenceIds()).containsExactly("case-1");
        assertThat(chat.calls).isEqualTo(2);

        chat.calls = 0;
        var replay = adjudicator.adjudicate(request(), analysis("case-1"));
        assertThat(replay.reasonCodes()).contains("SAFE_SEMANTIC_DOWNGRADE");
        assertThat(chat.calls).isZero();
    }

    @Test
    void aClaimDirectionMismatchGetsOneBoundedSemanticRepair() {
        var calls = new MemoryCalls();
        var chat = new SemanticChat(REVERSED_CLAIM_DIRECTION, FORWARD_CLAIM_DIRECTION, true);
        var adjudicator = adjudicator(chat, calls);

        var verdict = adjudicator.adjudicate(request(), claimAnalysis());

        assertThat(verdict.finalAdjudication().direction()).isEqualTo(FinalAdjudication.Direction.FORWARD);
        assertThat(chat.calls).isEqualTo(2);
        assertThat(chat.repairSystem).contains("review direction does not bind the cited claim");
        assertThat(calls.prompts).contains("causal-adjudication-prompt-v10-field-contract+semantic-v1");
    }

    @Test
    void aSecondSemanticViolationStaysBlockedAndDoesNotCallAgain() {
        var calls = new MemoryCalls();
        var chat = new SemanticChat(OUTSIDE_CATALOG, OUTSIDE_CATALOG, false);
        var adjudicator = adjudicator(chat, calls);

        assertThatThrownBy(() -> adjudicator.adjudicate(request(), analysis("case-1")))
                .isInstanceOf(SemanticContractException.class)
                .satisfies(failure -> assertThat(((SemanticContractException) failure).codes())
                        .contains("SEMANTIC_REPAIR_EXHAUSTED", "SEMANTIC:invalid-id:invented")
                        .anyMatch(code -> code.startsWith("SEMANTIC:catalog:"))
                        .anyMatch(code -> code.equals("SEMANTIC:allowed:1")));
        assertThat(chat.calls).isEqualTo(2);
        assertThat(calls.prompts).doesNotContain("causal-adjudication-prompt-v10-field-contract+repair-v2");

        chat.calls = 0;
        assertThatThrownBy(() -> adjudicator.adjudicate(request(), analysis("case-1")))
                .isInstanceOf(SemanticContractException.class);
        assertThat(chat.calls).isZero();
    }

    @Test
    void aSecondInvalidResponseRecordsEveryViolationAndDoesNotCallAgain() {
        var calls = new MemoryCalls();
        var chat = new ScriptedChat(false);
        var adjudicator = adjudicator(chat, calls);

        assertThatThrownBy(() -> adjudicator.adjudicate(request(), null))
                .isInstanceOf(ReviewSchemaException.class)
                .satisfies(failure -> assertThat(((ReviewSchemaException) failure).codes())
                        .contains("SCHEMA_REPAIR_EXHAUSTED")
                        .anyMatch(code -> code.startsWith("SCHEMA:missing ")));
        assertThat(chat.calls).isEqualTo(2);

        chat.calls = 0;
        assertThatThrownBy(() -> adjudicator.adjudicate(request(), null)).isInstanceOf(ReviewSchemaException.class);
        assertThat(chat.calls).isZero();
    }

    private static LlmCausalModelAdjudicator adjudicator(ChatModel chat, MemoryCalls calls) {
        return new LlmCausalModelAdjudicator(
                () -> chat,
                CausalModelReviewResources.loadFinal(),
                JsonMapper.builder().build(),
                "terra",
                "sol",
                mock(CausalityTelemetry.class),
                2,
                12,
                4.4,
                22,
                calls,
                () -> Instant.parse("2026-11-13T00:00:00Z"));
    }

    private static CausalAnalysisDetail analysis(String evidenceId) {
        var catalog = new CausalAnalysisDetail.CatalogEvidence(
                new UUID(0, 8), evidenceId, null, null, null, null, 1, false, null, "SECRET-BODY");
        return new CausalAnalysisDetail(
                2,
                null,
                null,
                null,
                null,
                null,
                null,
                0,
                null,
                null,
                0,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                List.of(catalog),
                null,
                null,
                null,
                null,
                null,
                null,
                List.of());
    }

    private static CausalAnalysisDetail claimAnalysis() {
        var catalog = new CausalAnalysisDetail.CatalogEvidence(
                new UUID(0, 6),
                "case-1",
                null,
                null,
                null,
                null,
                1,
                false,
                null,
                "reported link",
                "RELATION_CLAIM",
                new UUID(0, 8),
                new UUID(0, 6),
                new UUID(0, 7),
                "EXPLICIT",
                false);
        return new CausalAnalysisDetail(
                2,
                null,
                null,
                null,
                null,
                null,
                null,
                0,
                null,
                null,
                0,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                List.of(catalog),
                null,
                null,
                null,
                null,
                null,
                null,
                List.of());
    }

    private static PendingModelReview request() {
        var id = new UUID(0, 5);
        var review = new ModelReviewRequest(
                id,
                id,
                id,
                id,
                id,
                new UUID(0, 6),
                new UUID(0, 7),
                null,
                "a".repeat(64),
                CausalModelTier.TERRA,
                List.of("INSUFFICIENT_EVIDENCE"),
                Instant.parse("2026-11-13T00:00:00Z"));
        return new PendingModelReview(review, "{}", 1, null);
    }

    private static final class SemanticChat implements ChatModel {
        private final String first;
        private final String repaired;
        private final boolean repairSucceeds;
        private int calls;
        private String repairUser;
        private String repairSystem;

        private SemanticChat(String first, String repaired, boolean repairSucceeds) {
            this.first = first;
            this.repaired = repaired;
            this.repairSucceeds = repairSucceeds;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            calls++;
            var system = prompt.getInstructions().getFirst().getText();
            var repair = system.contains("Repair the evidence contract");
            if (repair) {
                repairSystem = system;
                repairUser = prompt.getInstructions().getLast().getText();
            }
            var text = repair && repairSucceeds ? repaired : first;
            var usage = new DefaultUsage(repair ? 20 : 11, repair ? 9 : 7);
            return new ChatResponse(
                    List.of(new Generation(new AssistantMessage(text))),
                    ChatResponseMetadata.builder().usage(usage).build());
        }

        @Override
        public ChatOptions getOptions() {
            return ChatOptions.builder().build();
        }
    }

    private static final class EmptyEvidenceChat implements ChatModel {
        private int calls;
        private String repairUser;
        private String repairSystem;

        @Override
        public ChatResponse call(Prompt prompt) {
            calls++;
            var system = prompt.getInstructions().getFirst().getText();
            var repair = system.contains("Do not reconsider the decision.");
            var text = """
                    {"outcome":"LLM_UNRESOLVED","relationType":null,"evidenceLevel":"HYPOTHESIZED",
                    "direction":"UNRESOLVED","directionEvidenceIds":[],"caseEvidenceIds":[],
                    "counterEvidenceIds":[],"mechanismSteps":[],"alternatives":[],
                    "temporalAssessment":"UNRESOLVED","temporalEvidenceIds":[],
                    "confidence":0.2,"reasonCodes":["INSUFFICIENT_EVIDENCE"],"rationale":"Empty evidence."}
                    """;
            if (repair) {
                repairSystem = system;
                repairUser = prompt.getInstructions().getLast().getText();
                text = VALID.replace("\"evidence\"", "\"case-1\"");
            }
            var usage = new DefaultUsage(repair ? 20 : 11, repair ? 9 : 7);
            return new ChatResponse(
                    List.of(new Generation(new AssistantMessage(text))),
                    ChatResponseMetadata.builder().usage(usage).build());
        }

        @Override
        public ChatOptions getOptions() {
            return ChatOptions.builder().build();
        }
    }

    private static final class ScriptedChat implements ChatModel {
        private final boolean repairSucceeds;
        private int calls;
        private boolean sawRepair;

        private ScriptedChat(boolean repairSucceeds) {
            this.repairSucceeds = repairSucceeds;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            calls++;
            var system = prompt.getInstructions().getFirst().getText();
            var repair = system.contains("Do not reconsider the decision.");
            sawRepair |= repair;
            var text = sawRepair && repairSucceeds ? VALID : "{\"outcome\":\"LLM_ACCEPT\"}";
            var usage = new DefaultUsage(repair ? 20 : 11, repair ? 9 : 7);
            return new ChatResponse(
                    List.of(new Generation(new AssistantMessage(text))),
                    ChatResponseMetadata.builder().usage(usage).build());
        }

        @Override
        public ChatOptions getOptions() {
            return ChatOptions.builder().build();
        }
    }

    private static final class MemoryCalls implements CausalModelReviewCallStore {
        private final List<Row> rows = new ArrayList<>();
        private final List<String> prompts = new ArrayList<>();
        private final AtomicInteger ids = new AtomicInteger();
        private String audit;

        @Override
        public Call begin(ModelReviewRequest request, String promptVersion, String model, Instant startedAt) {
            return open(promptVersion);
        }

        @Override
        public Call beginAdditional(ModelReviewRequest request, String promptVersion, String model, Instant startedAt) {
            return open(promptVersion);
        }

        @Override
        public void complete(
                ModelReviewRequest request,
                String promptVersion,
                String response,
                Integer inputTokens,
                Integer outputTokens,
                Long cachedInputTokens,
                long latencyMillis,
                Instant completedAt) {
            var row = find(promptVersion);
            row.state = State.COMPLETED;
            row.response = response;
            row.input = inputTokens;
            row.output = outputTokens;
        }

        @Override
        public void recordSemanticAudit(
                ModelReviewRequest request, String promptVersion, String auditJson, Instant recordedAt) {
            this.audit = auditJson;
        }

        @Override
        public void failed(ModelReviewRequest request, String promptVersion, String errorCode, Instant failedAt) {
            find(promptVersion).state = State.OUTCOME_UNKNOWN;
        }

        @Override
        public List<TierTokens> tokensSince(Instant since) {
            return List.of();
        }

        private Call open(String promptVersion) {
            prompts.add(promptVersion);
            var existing = rows.stream()
                    .filter(row -> row.prompt.equals(promptVersion))
                    .findFirst();
            if (existing.isPresent()) {
                var row = existing.orElseThrow();
                return new Call(row.state, row.response, row.input, row.output, null, 0);
            }
            rows.add(new Row(promptVersion));
            ids.incrementAndGet();
            return new Call(State.STARTED, null, null, null, null, 0);
        }

        private Row find(String promptVersion) {
            return row(promptVersion);
        }

        private Row row(String promptVersion) {
            return rows.stream()
                    .filter(row -> row.prompt.equals(promptVersion))
                    .findFirst()
                    .orElseThrow();
        }

        private static final class Row {
            private final String prompt;
            private State state = State.STARTED;
            private String response;
            private Integer input;
            private Integer output;

            private Row(String prompt) {
                this.prompt = prompt;
            }
        }
    }
}
