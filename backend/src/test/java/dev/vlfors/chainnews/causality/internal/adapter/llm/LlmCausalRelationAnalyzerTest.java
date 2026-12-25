package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisBatchInput;
import dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures;
import dev.vlfors.chainnews.causality.internal.application.analysis.InvalidBatchEnvelopeException;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelRoute;
import dev.vlfors.chainnews.causality.internal.application.analysis.PreparedBatch;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderCall;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderCallException;
import dev.vlfors.chainnews.causality.internal.domain.MechanismStep;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.READY;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.contexts;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.group;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.id;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LlmCausalRelationAnalyzerTest {
    private static final Pattern UUID_PATTERN =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final String VALID = """
            {"groups":[{"groupRef":"g1","pairs":[{"candidateRef":"c1","recommendedRelationType":null,
            "assessmentConclusion":"UNDETERMINED","reasonCodes":["INSUFFICIENT_EVIDENCE"],
            "confidence":0.2,"mechanismChain":[],"evidenceLinks":[],"alternativeCauses":[],
            "assumptions":[],"uncertaintyCodes":["NO_COUNTER_EVIDENCE_PROVIDED"],"uncertainties":[],
            "rationale":"Too little evidence."}],
            "comparativeOrder":["c1"],"competingCauses":[],"jointInfluenceSets":[],"uncertainties":[]}],
            "crossGroupObservations":[]}""";

    private final JsonMapper objectMapper = JsonMapper.builder().build();
    private final CausalPromptResources resources = CausalPromptResources.load();
    private final CausalPromptRenderer renderer = new CausalPromptRenderer(resources, objectMapper);

    @Test
    void stablePrefixIsByteIdenticalAcrossBatchesAndFreeOfDynamics() {
        var first = renderer.system();
        var second = new CausalPromptRenderer(CausalPromptResources.load(), objectMapper).system();
        assertThat(first).isEqualTo(second).contains("\"$id\"").doesNotContainPattern(UUID_PATTERN);
        var batch = batch(ModelRoute.STANDARD);
        var user = renderer.user(batch.input());
        assertThat(user)
                .contains("<untrusted_data>")
                .doesNotContain(batch.batchId().toString())
                .doesNotContainPattern(UUID_PATTERN);
    }

    @Test
    void statementsAreReducedToBoundedPlainText() {
        assertThat(CausalPromptRenderer.plain("<script>x</script> Deal <b>closed</b>\u0007\n now", 100))
                .isEqualTo("x Deal closed now");
        assertThat(CausalPromptRenderer.plain("a".repeat(700), 600)).hasSize(600);
    }

    @Test
    void renderedRelationClaimCarriesItsStoredMechanism() {
        var input = batch(ModelRoute.STANDARD).input();
        var claim = new AnalysisBatchInput.CatalogEvidence(
                "e99",
                input.events().getFirst().ref(),
                "publisher",
                Instant.EPOCH,
                "en",
                "A source says the first event affected the second.",
                "RELATION_CLAIM",
                input.events().getFirst().ref(),
                input.events().getLast().ref(),
                "PROPOSITION",
                "AUTHOR",
                null,
                false,
                "",
                true,
                "SUPPORTS",
                2,
                "intermediate demand fell before the final decline",
                "BOUND",
                true);
        var withClaim = new AnalysisBatchInput(
                input.batchId(),
                input.route(),
                input.events(),
                List.of(claim),
                input.groups(),
                input.crossGroupObservations(),
                input.qualityHints(),
                input.dispatchPairWork());

        assertThat(renderer.user(withClaim))
                .contains("\"mechanism\":\"intermediate demand fell before the final decline\"")
                .contains("\"bindingState\":\"BOUND\"")
                .contains("\"canonicalEvidence\":true");
    }

    @Test
    void renderedMechanismSeparatesGroundedLegsFromRetrievedOnlyLegs() {
        var original = batch(ModelRoute.STANDARD).input();
        var source = original.groups().getFirst().pairs().getFirst().sourceEventRef();
        var target = original.groups().getFirst().targetEventRef();
        var first = new AnalysisBatchInput.CatalogEvidence(
                "e91",
                source,
                "publisher",
                Instant.EPOCH,
                "en",
                "source caused intermediate",
                "RELATION_CLAIM",
                source,
                "v99",
                "PROPOSITION",
                "AUTHOR",
                null,
                false,
                "because",
                true,
                "SUPPORTS",
                2);
        var second = new AnalysisBatchInput.CatalogEvidence(
                "e92",
                "v99",
                "publisher",
                Instant.EPOCH,
                "en",
                "intermediate caused target",
                "RELATION_CLAIM",
                "v99",
                target,
                "PROPOSITION",
                "AUTHOR",
                null,
                false,
                "therefore",
                true,
                "SUPPORTS",
                2);
        var pair = original.groups().getFirst().pairs().getFirst();
        var withPath = new AnalysisBatchInput.InputPair(
                pair.ref(),
                pair.sourceEventRef(),
                pair.rank(),
                pair.temporalRelation(),
                pair.temporalPlausibility(),
                List.of(new AnalysisBatchInput.InputMechanismPath(List.of("v99"), List.of("e91", "e92"), 1)));
        var group = original.groups().getFirst();
        var input = new AnalysisBatchInput(
                original.batchId(),
                original.route(),
                original.events(),
                List.of(first, second),
                List.of(new AnalysisBatchInput.InputGroup(
                        group.ref(),
                        group.targetEventRef(),
                        group.chunkIndex(),
                        group.chunkCount(),
                        List.of(withPath))),
                false,
                original.qualityHints(),
                original.dispatchPairWork());

        assertThat(renderer.user(input))
                .contains("\"legs\"")
                .contains("\"evidenceState\":\"SOURCE_GROUNDED\"")
                .contains("\"relationClaimEvidenceRefs\":[\"e91\"]")
                .contains("\"relationClaimEvidenceRefs\":[\"e92\"]");
    }

    @Test
    void unresolvedClaimCannotMarkAMechanismLegAsGrounded() {
        var original = batch(ModelRoute.STANDARD).input();
        var pair = original.groups().getFirst().pairs().getFirst();
        var target = original.groups().getFirst().targetEventRef();
        var pending = new AnalysisBatchInput.CatalogEvidence(
                "e93",
                pair.sourceEventRef(),
                "publisher",
                Instant.EPOCH,
                "en",
                "possible link",
                "RELATION_CLAIM",
                pair.sourceEventRef(),
                target,
                "PROPOSITION",
                "AUTHOR",
                null,
                false,
                "because",
                true,
                "SUPPORTS",
                2,
                null,
                "PENDING_TARGET",
                false);
        var withPath = new AnalysisBatchInput.InputPair(
                pair.ref(),
                pair.sourceEventRef(),
                pair.rank(),
                pair.temporalRelation(),
                pair.temporalPlausibility(),
                List.of(new AnalysisBatchInput.InputMechanismPath(List.of("v99"), List.of("e93"), 1)));
        var group = original.groups().getFirst();
        var input = new AnalysisBatchInput(
                original.batchId(),
                original.route(),
                original.events(),
                List.of(pending),
                List.of(new AnalysisBatchInput.InputGroup(
                        group.ref(),
                        group.targetEventRef(),
                        group.chunkIndex(),
                        group.chunkCount(),
                        List.of(withPath))),
                false,
                original.qualityHints(),
                original.dispatchPairWork());

        assertThat(renderer.user(input))
                .contains("\"evidenceState\":\"FACT_INFERENCE_CANDIDATE\"")
                .contains("\"relationClaimEvidenceRefs\":[]");
    }

    @Test
    void decoderRejectsMarkdownUnknownPropertiesAndInvalidEnums() {
        var decoder = new CausalResponseDecoder(objectMapper);
        assertThat(decoder.violations(VALID)).isEmpty();
        assertThat(decoder.violations("```json\n" + VALID + "\n```")).containsExactly("$ [syntax]: malformed JSON");
        assertThat(decoder.violations(
                        VALID.replace("\"crossGroupObservations\":[]", "\"crossGroupObservations\":[],\"x\":1")))
                .isNotEmpty();
        assertThat(decoder.violations(VALID.replace("\"UNDETERMINED\"", "\"ACCEPTED\"")))
                .isNotEmpty();
    }

    @Test
    void typedEvidenceLinksAndContestedStepsAreDecodedWithIndependentDimensions() {
        var decoder = new CausalResponseDecoder(objectMapper);
        var supported = """
                {"groups":[{"groupRef":"g1","pairs":[{"candidateRef":"c1","recommendedRelationType":"CONTRIBUTES_TO",
                "assessmentConclusion":"CONTESTED","reasonCodes":["EVIDENCE_CONFLICT"],"confidence":0.4,
                "mechanismChain":[{"sequence":1,"causeRef":"SOURCE","effectRef":"TARGET","change":"Supply fell.",
                "evidenceRefs":["e1"],"support":"CONTESTED","uncertainties":[]}],
                "evidenceLinks":[{"evidenceRef":"e1","evidenceRole":"ALTERNATIVE_CAUSE","position":"SUPPORTS",
                "targetKind":"MECHANISM_STEP","targetRef":"s1","assertionMode":"IMPLICIT","strength":"WEAK",
                "rationale":"Mentions the plant."}],"alternativeCauses":[],"assumptions":[],
                "uncertaintyCodes":["EVIDENCE_CONFLICT"],"uncertainties":[],"rationale":"Contested."}],
                "comparativeOrder":["c1"],"competingCauses":[],"jointInfluenceSets":[],"uncertainties":[]}],
                "crossGroupObservations":[]}""";
        assertThat(decoder.violations(supported)).isEmpty();
        var assessment = decoder.decode(
                        supported,
                        new ProviderCall(
                                "fake",
                                "fake",
                                ModelRoute.STANDARD,
                                null,
                                null,
                                null,
                                1,
                                "stop",
                                "a".repeat(64),
                                "b".repeat(64),
                                false,
                                supported))
                .groups()
                .getFirst()
                .pairs()
                .getFirst()
                .assessment();
        assertThat(assessment.mechanismChain().getFirst().support()).isEqualTo(MechanismStep.Support.CONTESTED);
        assertThat(assessment.evidenceLinks()).singleElement().satisfies(link -> {
            assertThat(link.evidenceRole().name()).isEqualTo("ALTERNATIVE_CAUSE");
            assertThat(link.position().name()).isEqualTo("SUPPORTS");
            assertThat(link.targetRef()).isEqualTo("s1");
        });
        assertThat(decoder.violations(supported.replace("\"ALTERNATIVE_CAUSE\"", "\"CORRELATION\"")))
                .isNotEmpty();
        assertThat(decoder.violations(supported.replace("\"targetRef\":\"s1\"", "\"targetRef\":\"x1\"")))
                .isNotEmpty();
    }

    @Test
    void schemaInvalidResponseGetsExactlyOneRepair() {
        var model = new ScriptedChatModel(List.of("not json", VALID));
        var output = analyzer(model).analyze(batch(ModelRoute.STANDARD).input());
        assertThat(model.prompts).hasSize(2);
        assertThat(output.call().repaired()).isTrue();
        assertThat(output.groups().getFirst().pairs().getFirst().candidateRef()).isEqualTo("c1");

        var stillInvalid = new ScriptedChatModel(List.of("not json", "{\"groups\":[]}"));
        assertThatThrownBy(() -> analyzer(stillInvalid)
                        .analyze(batch(ModelRoute.STANDARD).input()))
                .isInstanceOf(InvalidBatchEnvelopeException.class);
        assertThat(stillInvalid.prompts).hasSize(2);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void providerFailureIsLoggedWithItsCauseButWithoutThePrompt(CapturedOutput output) {
        var failing = new ScriptedChatModel(List.of());
        var input = batch(ModelRoute.STANDARD).input();

        assertThatThrownBy(() -> analyzer(failing).analyze(input)).isInstanceOf(ProviderCallException.class);

        assertThat(output.getOut())
                .contains("Causal analysis provider call failed provider=fake model=standard-model")
                .contains("java.lang.IllegalStateException: provider timeout")
                .doesNotContain(renderer.user(input));
    }

    @Test
    void providerFailureIsRetryableAndPremiumRouteUsesItsModelAtTemperatureZero() {
        var failing = new ScriptedChatModel(List.of());
        assertThatThrownBy(() ->
                        analyzer(failing).analyze(batch(ModelRoute.STANDARD).input()))
                .isInstanceOf(ProviderCallException.class);

        var model = new ScriptedChatModel(List.of(VALID));
        analyzer(model).analyze(batch(ModelRoute.PREMIUM).input());
        assertThat(model.prompts.getFirst().getOptions().getModel()).isEqualTo("premium-model");
        assertThat(model.prompts.getFirst().getOptions().getTemperature()).isZero();
    }

    @Test
    void outerDeadlineInterruptsATransportThatIgnoresItsConfiguredTimeout() throws Exception {
        var interrupted = new AtomicBoolean();
        var hanging = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                try {
                    Thread.sleep(Duration.ofMinutes(5));
                    throw new AssertionError("provider call must have been interrupted");
                } catch (InterruptedException expected) {
                    interrupted.set(true);
                    throw new IllegalStateException("interrupted", expected);
                }
            }

            @Override
            public ChatOptions getOptions() {
                return ChatOptions.builder().build();
            }
        };
        var guarded = new LlmCausalRelationAnalyzer(
                () -> hanging,
                resources,
                renderer,
                new CausalResponseDecoder(objectMapper),
                "fake",
                "standard-model",
                "premium-model",
                "causal-routing-v1",
                1,
                Duration.ofMillis(50));

        assertThatThrownBy(() -> guarded.analyze(batch(ModelRoute.STANDARD).input()))
                .isInstanceOf(ProviderCallException.class)
                .hasMessageContaining("hard timeout");
        for (int attempt = 0; attempt < 20 && !interrupted.get(); attempt++) Thread.sleep(5);
        assertThat(interrupted).isTrue();
    }

    @Test
    void callKeepsTheProviderSpecificOptionsType() {
        var model = new ScriptedChatModel(
                List.of(VALID),
                OpenAiChatOptions.builder()
                        .baseUrl("https://provider.test")
                        .model("provider-default")
                        .build());

        analyzer(model).analyze(batch(ModelRoute.STANDARD).input());

        var options = model.prompts.getFirst().getOptions();
        assertThat(options)
                .as("OpenAiChatModel rejects portable DefaultChatOptions")
                .isInstanceOf(OpenAiChatOptions.class);
        assertThat(options.getModel()).isEqualTo("standard-model");
        assertThat(options.getTemperature()).isZero();
    }

    private LlmCausalRelationAnalyzer analyzer(ChatModel model) {
        return new LlmCausalRelationAnalyzer(
                () -> model,
                resources,
                renderer,
                new CausalResponseDecoder(objectMapper),
                "fake",
                "standard-model",
                "premium-model",
                "causal-routing-v1",
                1);
    }

    private static PreparedBatch batch(ModelRoute route) {
        var settings = CausalFixtures.settings();
        var planned = CausalFixtures.plan(settings, group(id(1), 1, id(11)), READY, contexts(id(1), id(11)));
        return PreparedBatch.prepare(UUID.randomUUID(), route, List.of(planned), false, "test", "test", 100, 100);
    }

    private static final class ScriptedChatModel implements ChatModel {
        private final ArrayDeque<String> responses;
        private final List<Prompt> prompts = new ArrayList<>();

        private final ChatOptions options;

        private ScriptedChatModel(List<String> responses) {
            this(responses, ChatOptions.builder().build());
        }

        private ScriptedChatModel(List<String> responses, ChatOptions options) {
            this.responses = new ArrayDeque<>(responses);
            this.options = options;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            prompts.add(prompt);
            if (responses.isEmpty()) throw new IllegalStateException("provider timeout");
            return new ChatResponse(List.of(new Generation(new AssistantMessage(responses.poll()))));
        }

        @Override
        public ChatOptions getOptions() {
            return options;
        }
    }
}
