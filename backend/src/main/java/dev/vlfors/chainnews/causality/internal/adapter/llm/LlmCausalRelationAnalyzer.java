package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.BenchmarkDispatchFence;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisBatchInput;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisBatchOutput;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalyzerDescriptor;
import dev.vlfors.chainnews.causality.internal.application.analysis.InvalidBatchEnvelopeException;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelRoute;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderCall;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderCallException;
import dev.vlfors.chainnews.causality.internal.application.analysis.RelationAnalyzer;
import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;
import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallRequest;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallStage;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallUsage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * One structured-output call per {@link AnalysisBatchInput}. It neither stores data nor
 * orchestrates: provider failures surface as {@link ProviderCallException}, a schema-invalid
 * response gets at most one repair and then {@link InvalidBatchEnvelopeException}. Temperature
 * is 0; the model is chosen by route from configuration.
 */
public final class LlmCausalRelationAnalyzer implements RelationAnalyzer<AnalysisBatchInput, AnalysisBatchOutput> {
    public static final String VERSION = "llm-causal-batch-analyzer-v2";
    private static final Logger LOG = LoggerFactory.getLogger(LlmCausalRelationAnalyzer.class);
    private static final int MAX_RAW_RESPONSE_CHARS = 65_536;

    private final Supplier<ChatModel> chatModel;
    private final CausalPromptResources resources;
    private final CausalPromptRenderer renderer;
    private final CausalResponseDecoder decoder;
    private final String provider;
    private final String standardModel;
    private final String premiumModel;
    private final int repairAttempts;
    private final AnalyzerDescriptor descriptor;
    private final BoundedProviderCall providerCalls;
    private final PaidCallGate paidCalls;

    public LlmCausalRelationAnalyzer(
            Supplier<ChatModel> chatModel,
            CausalPromptResources resources,
            CausalPromptRenderer renderer,
            CausalResponseDecoder decoder,
            String provider,
            String standardModel,
            String premiumModel,
            String routingPolicyVersion,
            int repairAttempts) {
        this(
                chatModel,
                resources,
                renderer,
                decoder,
                provider,
                standardModel,
                premiumModel,
                routingPolicyVersion,
                repairAttempts,
                Duration.ofSeconds(90),
                PaidCallGate.disabled());
    }

    public LlmCausalRelationAnalyzer(
            Supplier<ChatModel> chatModel,
            CausalPromptResources resources,
            CausalPromptRenderer renderer,
            CausalResponseDecoder decoder,
            String provider,
            String standardModel,
            String premiumModel,
            String routingPolicyVersion,
            int repairAttempts,
            Duration providerCallTimeout) {
        this(
                chatModel,
                resources,
                renderer,
                decoder,
                provider,
                standardModel,
                premiumModel,
                routingPolicyVersion,
                repairAttempts,
                providerCallTimeout,
                PaidCallGate.disabled());
    }

    public LlmCausalRelationAnalyzer(
            Supplier<ChatModel> chatModel,
            CausalPromptResources resources,
            CausalPromptRenderer renderer,
            CausalResponseDecoder decoder,
            String provider,
            String standardModel,
            String premiumModel,
            String routingPolicyVersion,
            int repairAttempts,
            Duration providerCallTimeout,
            PaidCallGate paidCalls) {
        this.chatModel = Objects.requireNonNull(chatModel);
        this.resources = Objects.requireNonNull(resources);
        this.renderer = Objects.requireNonNull(renderer);
        this.decoder = Objects.requireNonNull(decoder);
        this.provider = provider;
        this.standardModel = standardModel;
        this.premiumModel = premiumModel;
        this.repairAttempts = repairAttempts;
        this.providerCalls = new BoundedProviderCall(providerCallTimeout);
        this.paidCalls = Objects.requireNonNull(paidCalls);
        this.descriptor = new AnalyzerDescriptor(
                "llm-causal-batch",
                VERSION,
                Map.of(
                        "promptVersion",
                        resources.promptVersion(),
                        "promptDigest",
                        resources.promptDigest(),
                        "schemaVersion",
                        resources.schemaVersion(),
                        "schemaDigest",
                        resources.schemaDigest(),
                        "provider",
                        provider,
                        "standardModel",
                        standardModel,
                        "premiumModel",
                        premiumModel,
                        "routingPolicyVersion",
                        routingPolicyVersion,
                        "temperature",
                        "0"));
    }

    @Override
    public AnalyzerDescriptor descriptor() {
        return descriptor;
    }

    @Override
    public AnalysisBatchOutput analyze(AnalysisBatchInput input) {
        var model = input.route() == ModelRoute.PREMIUM ? premiumModel : standardModel;
        var system = renderer.system();
        var user = renderer.user(input);
        var started = System.nanoTime();
        var response = call(input.batchId().toString(), 1, "ANALYSIS", system, user, model, input.dispatchPairWork());
        var text = text(response);
        var errors = decoder.violations(text);
        var repaired = false;
        for (int attempt = 0; !errors.isEmpty() && attempt < repairAttempts; attempt++) {
            response = call(
                    input.batchId().toString(),
                    attempt + 1,
                    "SCHEMA_REPAIR",
                    system,
                    renderer.repair(errors, text),
                    model,
                    Map.of());
            text = text(response);
            errors = decoder.violations(text);
            repaired = true;
        }
        var call = metadata(
                response,
                input.route(),
                model,
                system + user,
                text,
                repaired,
                (System.nanoTime() - started) / 1_000_000);
        if (!errors.isEmpty()) throw new InvalidBatchEnvelopeException(errors, call);
        return decoder.decode(text, call);
    }

    private ChatResponse call(
            String workId,
            int semanticAttempt,
            String kind,
            String system,
            String user,
            String model,
            Map<String, AnalysisBatchInput.DispatchChannel> pairWork) {
        try {
            var provider = chatModel.get();
            // Start from the provider's own options: providers such as OpenAI reject portable
            // DefaultChatOptions and also need their transport settings (key, base URL, timeout).
            var options = provider.getOptions().mutate().temperature(0.0);
            if (model != null && !model.isBlank()) options.model(model);
            BenchmarkDispatchFence.admitAnalysis(pairWork.entrySet().stream()
                    .collect(Collectors.toUnmodifiableMap(
                            Map.Entry::getKey,
                            entry -> BenchmarkDispatchFence.PairChannel.valueOf(
                                    entry.getValue().name()))));
            var request = new PaidCallRequest(
                    PaidCallStage.LUNA,
                    workId,
                    semanticAttempt,
                    1,
                    kind,
                    this.provider,
                    model == null || model.isBlank() ? "default" : model,
                    PaidCallRequest.inputUpperBound(system, user));
            var response = paidCalls.callWithOutputLimit(
                    request,
                    maximum -> {
                        if (maximum != null) options.maxTokens(maximum);
                        var prompt =
                                new Prompt(List.of(new SystemMessage(system), new UserMessage(user)), options.build());
                        return providerCalls.invoke(() -> provider.call(prompt));
                    },
                    LlmCausalRelationAnalyzer::paidUsage);
            if (response == null || response.getResult() == null) {
                LOG.warn("Causal analysis provider returned no generation provider={} model={}", this.provider, model);
                throw new ProviderCallException("provider returned no generation", null);
            }
            recordUsage(response);
            return response;
        } catch (ProviderCallException failure) {
            throw failure;
        } catch (PaidBudgetBlockedException blocked) {
            throw blocked;
        } catch (BenchmarkDispatchFence.BenchmarkDispatchClosedException closed) {
            throw closed;
        } catch (BenchmarkDispatchFence.BenchmarkDispatchDeferredException deferred) {
            throw deferred;
        } catch (RuntimeException failure) {
            // The batch is released for retry without the cause; this is the only place it is visible.
            LOG.warn(
                    "Causal analysis provider call failed provider={} model={} error={}",
                    this.provider,
                    model,
                    failure.getClass().getName(),
                    failure);
            throw new ProviderCallException(
                    "provider call failed: " + failure.getClass().getSimpleName(), failure);
        }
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

    private static void recordUsage(ChatResponse response) {
        var usage =
                response.getMetadata() == null ? null : response.getMetadata().getUsage();
        if (usage != null && !(usage instanceof EmptyUsage)) {
            BenchmarkDispatchFence.recordUsage(
                    Math.max(0, usage.getPromptTokens()), Math.max(0, usage.getCompletionTokens()));
        } else {
            BenchmarkDispatchFence.recordUnknownUsage();
        }
    }

    private static String text(ChatResponse response) {
        var text = response.getResult().getOutput().getText();
        return text == null ? "" : text.strip();
    }

    private ProviderCall metadata(
            ChatResponse response,
            ModelRoute route,
            String model,
            String request,
            String text,
            boolean repaired,
            long latencyMillis) {
        var metadata = response.getMetadata();
        var usage = metadata == null ? null : metadata.getUsage();
        var reportedModel = metadata == null
                        || metadata.getModel() == null
                        || metadata.getModel().isBlank()
                ? model
                : metadata.getModel();
        var finish = response.getResult().getMetadata() == null
                ? null
                : response.getResult().getMetadata().getFinishReason();
        return new ProviderCall(
                provider,
                reportedModel,
                route,
                usage == null ? null : usage.getPromptTokens(),
                usage == null ? null : usage.getCompletionTokens(),
                usage == null ? null : usage.getCacheReadInputTokens(),
                latencyMillis,
                finish,
                CausalFingerprint.sha256(request),
                CausalFingerprint.sha256(text),
                repaired,
                text.length() > MAX_RAW_RESPONSE_CHARS ? text.substring(0, MAX_RAW_RESPONSE_CHARS) : text);
    }
}
