package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.application.extraction.ArticleForExtraction;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegmenter;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReferenceDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTimeDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleArgumentDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleCompleteness;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleRepairRequest;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractionCallException;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractor;
import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallRequest;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallUsage;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.web.client.ResourceAccessException;
import tools.jackson.databind.ObjectMapper;

import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class SpringAiEventExtractorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final EventExtractionPromptFactory promptFactory = new EventExtractionPromptFactory(objectMapper);
    private final EventExtractionResponseDecoder responseDecoder =
            new EventExtractionResponseDecoder(new EventExtractionJsonSchemaValidator(objectMapper), objectMapper);

    @Test
    void implementsTheApplicationPortAndDecodesTheRawModelResponse() {
        var chatModel = new RecordingChatModel("{\"eventMentions\":[],\"relationClaims\":[]}");
        EventExtractor extractor = extractor(chatModel);
        var article = article();
        var segments = new ArticleSegmenter().segment(article);

        var result = extractor.extract(article, segments);

        assertThat(result.mentions()).isEmpty();
        assertThat(result.relationClaims()).isEmpty();
        assertThat(extractor.version()).isEqualTo("spring-ai-event-extractor-v9");
        assertThat(extractor.schemaVersion())
                .isEqualTo("event-extraction-response-v8-open-mentions-v1+required-role-repair-response-v1");
        assertThat(extractor.metadata()).satisfies(metadata -> {
            assertThat(metadata.adapterVersion()).isEqualTo("spring-ai-event-extractor-v9");
            assertThat(metadata.promptVersion())
                    .isEqualTo(
                            "event-extraction-prompt-v13-episode-reference+event-coverage-audit-v1+required-role-repair-prompt-v1");
            assertThat(metadata.schemaVersion())
                    .isEqualTo("event-extraction-response-v8-open-mentions-v1+required-role-repair-response-v1");
            assertThat(metadata.repairVersion())
                    .isEqualTo("required-role-repair-prompt-v1+required-role-repair-response-v1");
            assertThat(metadata.model()).isEqualTo("test-model-v1");
        });
        assertThat(chatModel.callCount()).isEqualTo(1);

        var expected = promptFactory.create(article, segments);
        var actualPrompt = chatModel.prompt();
        assertThat(actualPrompt.getOptions()).isNull();
        assertThat(actualPrompt.getInstructions())
                .hasSize(2)
                .element(0)
                .isInstanceOfSatisfying(
                        SystemMessage.class,
                        message -> assertThat(message.getText()).isEqualTo(expected.systemInstruction()));
        assertThat(actualPrompt.getInstructions())
                .element(1)
                .isInstanceOfSatisfying(
                        UserMessage.class,
                        message -> assertThat(message.getText()).isEqualTo(expected.userMessage()));
    }

    @Test
    void passesLocalEpisodeReferencesFromTheExistingExtractionCall() {
        var chatModel = new RecordingChatModel("""
                {"eventMentions":[
                    {"key":"E1","type":"ACQUISITION","statement":"Acme acquired Beta","modality":"OCCURRED"},
                    {"key":"E2","type":"ACQUISITION","statement":"the acquisition","modality":"OCCURRED",
                     "episodeReference":{"anchorKey":"E1","anchorQuote":"Acme acquired Beta",
                                         "referenceQuote":"the acquisition"}}
                ]}
                """);
        var article = article();

        var result = extractor(chatModel).extract(article, new ArticleSegmenter().segment(article));

        assertThat(result.episodeReferences()).singleElement().satisfies(reference -> {
            assertThat(reference.anchorIndex()).isZero();
            assertThat(reference.mentionIndex()).isOne();
            assertThat(reference.anchorQuote()).isEqualTo("Acme acquired Beta");
        });
        assertThat(chatModel.callCount()).isOne();
    }

    @Test
    void propositionModeKeepsTheSeparatePassInTheVersion() {
        var propositionPromptFactory = new EventExtractionPromptFactory(objectMapper, true);
        var propositionDecoder = new EventExtractionResponseDecoder(
                new EventExtractionJsonSchemaValidator(objectMapper, true), objectMapper);
        var extractor = new SpringAiEventExtractor(
                new RecordingChatModel("{\"eventMentions\":[],\"relationClaims\":[]}"),
                propositionPromptFactory,
                propositionDecoder,
                new RequiredRoleRepairPromptFactory(objectMapper, propositionPromptFactory),
                new RequiredRoleRepairResponseDecoder(objectMapper),
                "test-model-v1");

        var result = extractor.extract(article(), new ArticleSegmenter().segment(article()));

        assertThat(result.mentions()).isEmpty();
        assertThat(extractor.metadata()).satisfies(metadata -> {
            assertThat(metadata.promptVersion())
                    .isEqualTo(
                            "event-extraction-prompt-v13-episode-reference+semantic-proposition-pass-v5-market-binding+proposition-completeness-repair-v2-market-binding+event-coverage-audit-v1+causal-endpoint-recovery-v2-reference-binding+required-role-repair-prompt-v1");
            assertThat(metadata.promptVersion().length())
                    .as("event_extraction_runs.prompt_version is varchar(255)")
                    .isLessThanOrEqualTo(255);
            assertThat(metadata.schemaVersion())
                    .isEqualTo("event-extraction-response-v8-open-mentions-v1+required-role-repair-response-v1");
        });
    }

    @Test
    void causalEndpointRecoveryUsesTheMentionDecoderAndItsOwnPrompt() {
        var propositionPromptFactory = new EventExtractionPromptFactory(objectMapper, true);
        var chatModel = new RecordingChatModel("{\"eventMentions\":[]}");
        var extractor = new SpringAiEventExtractor(
                chatModel,
                propositionPromptFactory,
                new EventExtractionResponseDecoder(
                        new EventExtractionJsonSchemaValidator(objectMapper, true), objectMapper),
                new RequiredRoleRepairPromptFactory(objectMapper, propositionPromptFactory),
                new RequiredRoleRepairResponseDecoder(objectMapper),
                "test-model-v1");
        var article = article();
        var segments = new ArticleSegmenter().segment(article);

        var recovered = extractor.recoverCausalEndpoints(article, segments, List.of());

        assertThat(extractor.causalEndpointRecoveryEnabled()).isTrue();
        assertThat(recovered.mentions()).isEmpty();
        assertThat(recovered.relationClaims()).isEmpty();
        assertThat(chatModel.callCount()).isEqualTo(1);
        assertThat(chatModel.prompt().getInstructions().getFirst().getText()).contains("Causal Endpoint Recovery v1");
    }

    @Test
    void mapsProviderUsageAndLeavesItUnknownWhenTheProviderReportsNone() {
        var withUsage = new ChatResponse(
                List.of(new Generation(new AssistantMessage("{}"))),
                ChatResponseMetadata.builder().usage(new DefaultUsage(120, 30)).build());

        var usage = SpringAiEventExtractor.usage(withUsage);

        assertThat(usage.inputTokens()).isEqualTo(120);
        assertThat(usage.outputTokens()).isEqualTo(30);
        assertThat(SpringAiEventExtractor.usage(new ChatResponse(List.of(new Generation(new AssistantMessage("{}"))))))
                .as("no provider usage is unknown, not zero")
                .isNull();
    }

    @Test
    void repairCallsTheSameModelOnceWithTheRepairPrompt() {
        var chatModel = new RecordingChatModel("""
                {"patches":[{"mentionIndex":0,"arguments":[{"role":"TARGET",
                "value":"Beta","evidence":{"segmentId":"P001",
                "quote":"acquired Beta"}}]}]}
                """);
        var article = article();
        var segments = new ArticleSegmenter().segment(article);
        var draft = new EventMentionDraft(
                EventType.ACQUISITION,
                "Acme acquired Beta",
                EventModality.OCCURRED,
                null,
                List.of(new EventArgumentDraft(EventArgumentRole.BUYER, "Acme", "P001")),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")));
        var request = new RequiredRoleRepairRequest(
                0,
                EventType.ACQUISITION,
                new RequiredRoleCompleteness(Set.of(EventArgumentRole.TARGET), Set.of(), Map.of()));

        var patches = extractor(chatModel).repairRequiredRoles(article, segments, List.of(draft), List.of(request));

        assertThat(chatModel.callCount()).isEqualTo(1);
        assertThat(patches)
                .singleElement()
                .satisfies(patch -> assertThat(patch.arguments())
                        .singleElement()
                        .extracting(RequiredRoleArgumentDraft::quote)
                        .isEqualTo("acquired Beta"));
        assertThat(chatModel.prompt().getInstructions().getFirst().getText())
                .startsWith("# ChainNews Required-Role Repair");
    }

    @Test
    void rejectsAnInvalidModelResponseThroughTheExistingDecoder() {
        var chatModel = new RecordingChatModel("{\"events\":[]}");
        var article = article();

        assertThatExceptionOfType(InvalidEventExtractionResponseException.class)
                .isThrownBy(() -> extractor(chatModel).extract(article, new ArticleSegmenter().segment(article)));
    }

    @Test
    void rejectsAResponseWithoutAGeneration() {
        ChatModel chatModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of());
            }

            @Override
            public ChatOptions getOptions() {
                return modelOptions();
            }
        };
        var article = article();

        assertThatExceptionOfType(InvalidEventExtractionResponseException.class)
                .isThrownBy(() -> extractor(chatModel).extract(article, new ArticleSegmenter().segment(article)))
                .satisfies(exception -> assertThat(exception.violations())
                        .containsExactly("$ [model]: response contains no generation"));
    }

    @Test
    void convertsChatModelFailuresToAnExtractionCallException() {
        var providerFailure = new IllegalStateException("provider-specific failure");
        ChatModel chatModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                throw providerFailure;
            }

            @Override
            public ChatOptions getOptions() {
                return modelOptions();
            }
        };
        var article = article();

        assertThatExceptionOfType(EventExtractionCallException.class)
                .isThrownBy(() -> extractor(chatModel).extract(article, new ArticleSegmenter().segment(article)))
                .withMessage("Event extraction model call failed")
                .withCause(providerFailure);
    }

    @Test
    void convertsTimeoutsToAnExtractionCallException() {
        var timeoutFailure = new ResourceAccessException(
                "Event extraction request timed out", new SocketTimeoutException("read timed out"));
        ChatModel chatModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                throw timeoutFailure;
            }

            @Override
            public ChatOptions getOptions() {
                return modelOptions();
            }
        };
        var article = article();

        assertThatExceptionOfType(EventExtractionCallException.class)
                .isThrownBy(() -> extractor(chatModel).extract(article, new ArticleSegmenter().segment(article)))
                .withMessage("Event extraction model call failed")
                .withCause(timeoutFailure);
    }

    @Test
    void appliesTheReservedOutputLimitWhenDispatchingTheExtraction() {
        var chatModel = new RecordingChatModel("{\"eventMentions\":[],\"relationClaims\":[]}");
        var article = article();
        var segments = new ArticleSegmenter().segment(article);
        var expected = promptFactory.create(article, segments);
        var reservedOutputTokens = 37;
        var gate = new PaidCallGate() {
            @Override
            public boolean enabled() {
                return true;
            }

            @Override
            public <T> T call(PaidCallRequest request, Supplier<T> providerCall, Function<T, PaidCallUsage> usage) {
                throw new AssertionError("extraction must use the reserved output limit");
            }

            @Override
            public <T> T callWithOutputLimit(
                    PaidCallRequest request, Function<Integer, T> providerCall, Function<T, PaidCallUsage> usage) {
                assertThat(request.reservedInputTokens())
                        .isEqualTo(
                                PaidCallRequest.inputUpperBound(expected.systemInstruction(), expected.userMessage()));
                assertThat(chatModel.callCount()).isZero();
                return providerCall.apply(reservedOutputTokens);
            }
        };

        extractor(chatModel, gate).extract(article, segments);

        assertThat(chatModel.callCount()).isEqualTo(1);
        assertThat(chatModel.prompt().getOptions().getMaxTokens()).isEqualTo(reservedOutputTokens);
        assertThat(chatModel.prompt().getOptions().getModel()).isEqualTo("test-model-v1");
    }

    @Test
    void preservesBudgetBlockForKafkaScheduling() {
        var blocked = new PaidCallGate() {
            @Override
            public boolean enabled() {
                return true;
            }

            @Override
            public <T> T call(PaidCallRequest request, Supplier<T> providerCall, Function<T, PaidCallUsage> usage) {
                throw new PaidBudgetBlockedException("RUN_OUTPUT_TOKEN_LIMIT");
            }
        };
        var article = article();

        assertThatExceptionOfType(PaidBudgetBlockedException.class)
                .isThrownBy(() -> extractor(new RecordingChatModel("{}"), blocked)
                        .extract(article, new ArticleSegmenter().segment(article)))
                .withMessageContaining("RUN_OUTPUT_TOKEN_LIMIT");
    }

    private SpringAiEventExtractor extractor(ChatModel chatModel) {
        return extractor(chatModel, PaidCallGate.disabled());
    }

    private SpringAiEventExtractor extractor(ChatModel chatModel, PaidCallGate paidCalls) {
        return new SpringAiEventExtractor(
                chatModel,
                promptFactory,
                responseDecoder,
                new RequiredRoleRepairPromptFactory(objectMapper, promptFactory),
                new RequiredRoleRepairResponseDecoder(objectMapper),
                "test-model-v1",
                paidCalls);
    }

    private static ArticleForExtraction article() {
        return new ArticleForExtraction(
                UUID.fromString("10000000-0000-0000-0000-000000000015"),
                "Acme acquisition",
                Instant.parse("2026-10-15T08:00:00Z"),
                "en",
                "Acme acquired Beta.");
    }

    private static final class RecordingChatModel implements ChatModel {

        private final String response;
        private Prompt prompt;
        private int callCount;

        private RecordingChatModel(String response) {
            this.response = response;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            this.prompt = prompt;
            callCount++;
            return new ChatResponse(List.of(new Generation(new AssistantMessage(response))));
        }

        @Override
        public ChatOptions getOptions() {
            return modelOptions();
        }

        private Prompt prompt() {
            return prompt;
        }

        private int callCount() {
            return callCount;
        }
    }

    private static ChatOptions modelOptions() {
        return ChatOptions.builder().model("test-model-v1").build();
    }
}
