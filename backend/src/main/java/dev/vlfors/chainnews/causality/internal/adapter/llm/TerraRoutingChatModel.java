package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderFailureCode;
import dev.vlfors.chainnews.causality.internal.application.port.CausalProviderRouteAttemptStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;
import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;
import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallRequest;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallStage;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallUsage;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Routes only the configured Terra model through ordered providers. Other model
 * calls continue to use the shared OpenRouter model unchanged.
 */
final class TerraRoutingChatModel implements ChatModel {
    private static final Logger LOG = LoggerFactory.getLogger(TerraRoutingChatModel.class);

    private final ChatModel sharedModel;
    private final String terraModel;
    private final List<Route> routes;
    private final CausalProviderRouteAttemptStore attempts;
    private final CausalityClock clock;
    private final Double inputCostPerMillionUsd;
    private final Double outputCostPerMillionUsd;
    private final PaidCallGate paidCalls;

    TerraRoutingChatModel(ChatModel sharedModel, String terraModel, List<Route> directRoutes, String openrouterModel) {
        this(
                sharedModel,
                terraModel,
                directRoutes,
                openrouterModel,
                CausalProviderRouteAttemptStore.noop(),
                Instant::now,
                null,
                null,
                PaidCallGate.disabled());
    }

    TerraRoutingChatModel(
            ChatModel sharedModel,
            String terraModel,
            List<Route> directRoutes,
            String openrouterModel,
            CausalProviderRouteAttemptStore attempts,
            CausalityClock clock) {
        this(sharedModel, terraModel, directRoutes, openrouterModel, attempts, clock, null, null);
    }

    TerraRoutingChatModel(
            ChatModel sharedModel,
            String terraModel,
            List<Route> directRoutes,
            String openrouterModel,
            CausalProviderRouteAttemptStore attempts,
            CausalityClock clock,
            Double inputCostPerMillionUsd,
            Double outputCostPerMillionUsd) {
        this(
                sharedModel,
                terraModel,
                directRoutes,
                openrouterModel,
                attempts,
                clock,
                inputCostPerMillionUsd,
                outputCostPerMillionUsd,
                PaidCallGate.disabled());
    }

    TerraRoutingChatModel(
            ChatModel sharedModel,
            String terraModel,
            List<Route> directRoutes,
            String openrouterModel,
            CausalProviderRouteAttemptStore attempts,
            CausalityClock clock,
            Double inputCostPerMillionUsd,
            Double outputCostPerMillionUsd,
            PaidCallGate paidCalls) {
        this.sharedModel = Objects.requireNonNull(sharedModel);
        this.terraModel = requireText(terraModel, "terraModel");
        this.routes = new ArrayList<>(List.copyOf(directRoutes));
        this.routes.add(new Route("openrouter", sharedModel, requireText(openrouterModel, "openrouterModel")));
        this.attempts = Objects.requireNonNull(attempts);
        this.clock = Objects.requireNonNull(clock);
        this.inputCostPerMillionUsd = inputCostPerMillionUsd;
        this.outputCostPerMillionUsd = outputCostPerMillionUsd;
        this.paidCalls = Objects.requireNonNull(paidCalls);
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        Objects.requireNonNull(prompt);
        if (!terraModel.equals(requestedModel(prompt))) return sharedModel.call(prompt);

        RuntimeException lastFailure = null;
        for (int index = 0; index < routes.size(); index++) {
            var route = routes.get(index);
            var context = ProviderRouteAuditContext.current();
            var startedAt = clock.now();
            var attemptId = context == null || context.request() == null
                    ? null
                    : attempts.started(
                            context.request(),
                            context.promptVersion(),
                            route.provider(),
                            route.modelName(),
                            index + 1,
                            startedAt);
            ChatResponse response;
            try {
                var routed = rewrite(prompt, route);
                var budgetRequest = new PaidCallRequest(
                        PaidCallStage.TERRA,
                        context == null ? promptFingerprint(prompt) : context.budgetWorkId(),
                        context == null ? 1 : context.workflowAttempt(),
                        index + 1,
                        context == null ? "REVIEW" : context.kind(),
                        route.provider(),
                        route.modelName(),
                        PaidCallRequest.inputUpperBound(routed.getInstructions().stream()
                                .map(message -> message.getText())
                                .toArray(String[]::new)));
                response = paidCalls.callWithOutputLimit(
                        budgetRequest,
                        maximum -> {
                            if (maximum == null) return route.model().call(routed);
                            var options = routed.getOptions()
                                    .mutate()
                                    .maxTokens(maximum)
                                    .build();
                            return route.model().call(new Prompt(routed.getInstructions(), options));
                        },
                        TerraRoutingChatModel::paidUsage);
            } catch (PaidBudgetBlockedException blocked) {
                throw blocked;
            } catch (RuntimeException failure) {
                if (attemptId != null) {
                    attempts.failed(
                            attemptId,
                            context.request(),
                            context.promptVersion(),
                            route.provider(),
                            route.modelName(),
                            index + 1,
                            outcomeUnknown(failure) ? "OUTCOME_UNKNOWN" : "FAILED",
                            ProviderFailureCode.classify(failure),
                            Duration.between(startedAt, clock.now()),
                            clock.now());
                }
                lastFailure = failure;
                var finalRoute = index == routes.size() - 1;
                if (finalRoute || !fallbackEligible(failure)) throw failure;
                LOG.warn(
                        "Terra provider unavailable; trying next route provider={} model={} error={}",
                        route.provider(),
                        route.modelName(),
                        failure.getClass().getSimpleName());
                continue;
            }
            if (attemptId != null) {
                var usage = response == null || response.getMetadata() == null
                        ? null
                        : response.getMetadata().getUsage();
                attempts.completed(
                        attemptId,
                        context.request(),
                        context.promptVersion(),
                        route.provider(),
                        route.modelName(),
                        index + 1,
                        usage == null ? null : usage.getPromptTokens(),
                        usage == null ? null : usage.getCompletionTokens(),
                        usage == null ? null : usage.getCacheReadInputTokens(),
                        estimatedCost(usage),
                        Duration.between(startedAt, clock.now()),
                        clock.now());
            }
            return response;
        }
        throw lastFailure == null ? new IllegalStateException("Terra provider chain is empty") : lastFailure;
    }

    private static PaidCallUsage paidUsage(ChatResponse response) {
        var usage = response == null || response.getMetadata() == null
                ? null
                : response.getMetadata().getUsage();
        if (usage == null || usage instanceof EmptyUsage) {
            return new PaidCallUsage(null, null, null);
        }
        return new PaidCallUsage(
                number(usage.getPromptTokens()),
                number(usage.getCompletionTokens()),
                usage.getCacheReadInputTokens(),
                response.getMetadata().getId());
    }

    private static Long number(Number value) {
        return value == null ? null : value.longValue();
    }

    private static String promptFingerprint(Prompt prompt) {
        var joined = prompt.getInstructions().stream()
                .map(message -> message.getText())
                .collect(Collectors.joining("\u0000"));
        return CausalFingerprint.sha256(joined);
    }

    private Double estimatedCost(Usage usage) {
        if (usage == null || inputCostPerMillionUsd == null || outputCostPerMillionUsd == null) return null;
        var input = usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
        var output = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
        return (input * inputCostPerMillionUsd + output * outputCostPerMillionUsd) / 1_000_000.0;
    }

    @Override
    public ChatOptions getOptions() {
        return sharedModel.getOptions();
    }

    private static Prompt rewrite(Prompt prompt, Route route) {
        var builder = route.model().getOptions().mutate().model(route.modelName());
        var requested = prompt.getOptions();
        if (requested != null) copyPortableOptions(requested, builder);
        return new Prompt(prompt.getInstructions(), builder.build());
    }

    private static void copyPortableOptions(ChatOptions source, ChatOptions.Builder<?> target) {
        if (source.getTemperature() != null) target.temperature(source.getTemperature());
        if (source.getMaxTokens() != null) target.maxTokens(source.getMaxTokens());
        if (source.getFrequencyPenalty() != null) target.frequencyPenalty(source.getFrequencyPenalty());
        if (source.getPresencePenalty() != null) target.presencePenalty(source.getPresencePenalty());
        if (source.getStopSequences() != null) target.stopSequences(source.getStopSequences());
        if (source.getTopK() != null) target.topK(source.getTopK());
        if (source.getTopP() != null) target.topP(source.getTopP());
    }

    private static String requestedModel(Prompt prompt) {
        return prompt.getOptions() == null ? null : prompt.getOptions().getModel();
    }

    static boolean fallbackEligible(Throwable failure) {
        for (var current = failure; current != null; current = current.getCause()) {
            if (current instanceof TransientAiException
                    || current instanceof ResourceAccessException
                    || current instanceof SocketTimeoutException
                    || current instanceof ConnectException
                    || current instanceof IOException) {
                return true;
            }
            if (current instanceof RestClientResponseException response
                    && (response.getStatusCode().value() == 429
                            || response.getStatusCode().is5xxServerError())) {
                return true;
            }
        }
        return false;
    }

    /** Timeouts and generic transient provider failures may have reached the remote service. */
    static boolean outcomeUnknown(Throwable failure) {
        for (var current = failure; current != null; current = current.getCause()) {
            if (current instanceof SocketTimeoutException || current instanceof TransientAiException) return true;
            if (current instanceof ResourceAccessException && !(rootCause(current) instanceof ConnectException)) {
                return true;
            }
        }
        return false;
    }

    private static Throwable rootCause(Throwable failure) {
        var current = failure;
        while (current.getCause() != null && current.getCause() != current) current = current.getCause();
        return current;
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.strip();
    }

    record Route(String provider, ChatModel model, String modelName) {
        Route {
            provider = requireText(provider, "provider");
            model = Objects.requireNonNull(model);
            modelName = requireText(modelName, "modelName");
        }
    }
}
