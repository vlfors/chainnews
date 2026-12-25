package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewRequest;
import dev.vlfors.chainnews.causality.internal.application.port.CausalProviderRouteAttemptStore;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallRequest;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallUsage;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.web.client.ResourceAccessException;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TerraRoutingChatModelTest {
    private static final String TERRA = "terra-logical-route";

    @Test
    void usesGroqFirstAndRewritesTheProviderModel() {
        var groq = new RecordingChatModel("groq-default");
        var cloudflare = new RecordingChatModel("cf-default");
        var openrouter = new RecordingChatModel("or-default");
        var routing = routing(groq, cloudflare, openrouter);

        routing.call(prompt(TERRA));

        assertThat(groq.models).containsExactly("qwen/qwen3.8-27b");
        assertThat(groq.temperatures).containsExactly(0.25);
        assertThat(cloudflare.calls).isZero();
        assertThat(openrouter.calls).isZero();
    }

    @Test
    void fallsBackThroughCloudflareToOpenRouterOnTransientFailures() {
        var groq = new RecordingChatModel("groq-default", new TransientAiException("quota"));
        var cloudflare = new RecordingChatModel("cf-default", new TransientAiException("capacity"));
        var openrouter = new RecordingChatModel("or-default");

        routing(groq, cloudflare, openrouter).call(prompt(TERRA));

        assertThat(groq.calls).isOne();
        assertThat(cloudflare.models).containsExactly("@cf/qwen/qwen3.8-27b");
        assertThat(openrouter.models).containsExactly("qwen/qwen3.8-27b:free");
    }

    @Test
    void appliesTheReservedOutputLimitToEveryDispatchedRoute() {
        var groq = new RecordingChatModel("groq-default", new TransientAiException("quota"));
        var openrouter = new RecordingChatModel("or-default");
        var budget = new PaidCallGate() {
            @Override
            public boolean enabled() {
                return true;
            }

            @Override
            public void registerArticle(String articleWorkId) {
                throw new AssertionError("unexpected article registration");
            }

            @Override
            public <T> T call(PaidCallRequest request, Supplier<T> providerCall, Function<T, PaidCallUsage> usage) {
                throw new AssertionError("provider call requires a reserved output limit");
            }

            @Override
            public <T> T callWithOutputLimit(
                    PaidCallRequest request, Function<Integer, T> providerCall, Function<T, PaidCallUsage> usage) {
                return providerCall.apply(request.provider().equals("groq") ? 37 : 41);
            }
        };
        var routing = new TerraRoutingChatModel(
                openrouter,
                TERRA,
                List.of(new TerraRoutingChatModel.Route("groq", groq, "groq-model")),
                "openrouter-model",
                new RecordingAttempts(),
                () -> Instant.EPOCH,
                null,
                null,
                budget);

        routing.call(prompt(TERRA));

        assertThat(groq.outputLimits).containsExactly(37);
        assertThat(openrouter.outputLimits).containsExactly(41);
        assertThat(openrouter.models).containsExactly("openrouter-model");
    }

    @Test
    void timeoutInsideFailoverIsAuditedAsUnknownBeforeTheNextRouteSucceeds() {
        var timeout = new ResourceAccessException("read timed out", new SocketTimeoutException("read timed out"));
        var groq = new RecordingChatModel("groq-default", timeout);
        var cloudflare = new RecordingChatModel("cf-default");
        var openrouter = new RecordingChatModel("or-default");
        var audit = new RecordingAttempts();
        var now = Instant.parse("2026-11-15T00:00:00Z");
        var routing = new TerraRoutingChatModel(
                openrouter,
                TERRA,
                List.of(
                        new TerraRoutingChatModel.Route("groq", groq, "qwen/qwen3.8-27b"),
                        new TerraRoutingChatModel.Route("cloudflare", cloudflare, "@cf/qwen/qwen3.8-27b")),
                "qwen/qwen3.8-27b:free",
                audit,
                () -> now);

        ProviderRouteAuditContext.call(request(), "review-prompt-v1", () -> routing.call(prompt(TERRA)));

        assertThat(audit.events)
                .containsExactly(
                        "STARTED:groq:qwen/qwen3.8-27b:1",
                        "OUTCOME_UNKNOWN:groq:qwen/qwen3.8-27b:1:PROVIDER_TIMEOUT",
                        "STARTED:cloudflare:@cf/qwen/qwen3.8-27b:2",
                        "COMPLETED:cloudflare:@cf/qwen/qwen3.8-27b:2");
        assertThat(groq.calls).isOne();
        assertThat(cloudflare.calls).isOne();
        assertThat(openrouter.calls).isZero();
    }

    @Test
    void doesNotHidePermanentConfigurationOrAuthenticationFailures() {
        var failure = new NonTransientAiException("invalid key");
        var groq = new RecordingChatModel("groq-default", failure);
        var cloudflare = new RecordingChatModel("cf-default");
        var openrouter = new RecordingChatModel("or-default");

        assertThatThrownBy(() -> routing(groq, cloudflare, openrouter).call(prompt(TERRA)))
                .isSameAs(failure);
        assertThat(cloudflare.calls).isZero();
        assertThat(openrouter.calls).isZero();
    }

    @Test
    void leavesNonTerraCallsOnTheSharedModel() {
        var groq = new RecordingChatModel("groq-default");
        var cloudflare = new RecordingChatModel("cf-default");
        var openrouter = new RecordingChatModel("or-default");

        routing(groq, cloudflare, openrouter).call(prompt("openai/gpt-5.6-sol"));

        assertThat(groq.calls).isZero();
        assertThat(cloudflare.calls).isZero();
        assertThat(openrouter.models).containsExactly("openai/gpt-5.6-sol");
    }

    private static TerraRoutingChatModel routing(ChatModel groq, ChatModel cloudflare, ChatModel openrouter) {
        return new TerraRoutingChatModel(
                openrouter,
                TERRA,
                List.of(
                        new TerraRoutingChatModel.Route("groq", groq, "qwen/qwen3.8-27b"),
                        new TerraRoutingChatModel.Route("cloudflare", cloudflare, "@cf/qwen/qwen3.8-27b")),
                "qwen/qwen3.8-27b:free");
    }

    private static Prompt prompt(String model) {
        return new Prompt(
                "test", ChatOptions.builder().model(model).temperature(0.25).build());
    }

    private static ModelReviewRequest request() {
        return new ModelReviewRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                "a".repeat(64),
                CausalModelTier.TERRA,
                List.of("TEST"),
                Instant.parse("2026-11-15T00:00:00Z"));
    }

    private static final class RecordingAttempts implements CausalProviderRouteAttemptStore {
        private final List<String> events = new ArrayList<>();

        @Override
        public UUID started(
                ModelReviewRequest request,
                String promptVersion,
                String provider,
                String providerModel,
                int routeOrdinal,
                Instant at) {
            events.add("STARTED:" + provider + ":" + providerModel + ":" + routeOrdinal);
            return UUID.randomUUID();
        }

        @Override
        public void completed(
                UUID attemptId,
                ModelReviewRequest request,
                String promptVersion,
                String provider,
                String providerModel,
                int routeOrdinal,
                Integer inputTokens,
                Integer outputTokens,
                Long cachedInputTokens,
                Double estimatedCostUsd,
                Duration latency,
                Instant at) {
            events.add("COMPLETED:" + provider + ":" + providerModel + ":" + routeOrdinal);
        }

        @Override
        public void failed(
                UUID attemptId,
                ModelReviewRequest request,
                String promptVersion,
                String provider,
                String providerModel,
                int routeOrdinal,
                String status,
                String errorCode,
                Duration latency,
                Instant at) {
            events.add(status + ":" + provider + ":" + providerModel + ":" + routeOrdinal + ":" + errorCode);
        }
    }

    private static final class RecordingChatModel implements ChatModel {
        private final ChatOptions options;
        private final RuntimeException failure;
        private final List<String> models = new ArrayList<>();
        private final List<Double> temperatures = new ArrayList<>();
        private final List<Integer> outputLimits = new ArrayList<>();
        private int calls;

        private RecordingChatModel(String defaultModel) {
            this(defaultModel, null);
        }

        private RecordingChatModel(String defaultModel, RuntimeException failure) {
            this.options =
                    ChatOptions.builder().model(defaultModel).temperature(0.0).build();
            this.failure = failure;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            calls++;
            models.add(prompt.getOptions().getModel());
            temperatures.add(prompt.getOptions().getTemperature());
            outputLimits.add(prompt.getOptions().getMaxTokens());
            if (failure != null) throw failure;
            return null;
        }

        @Override
        public ChatOptions getOptions() {
            return options;
        }
    }
}
