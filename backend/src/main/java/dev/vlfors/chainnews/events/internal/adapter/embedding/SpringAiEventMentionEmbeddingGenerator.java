package dev.vlfors.chainnews.events.internal.adapter.embedding;

import dev.vlfors.chainnews.BenchmarkDispatchFence;
import dev.vlfors.chainnews.events.internal.application.embedding.EmbeddingGeneratorDescriptor;
import dev.vlfors.chainnews.events.internal.application.embedding.EmbeddingUnavailableException;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionEmbeddingGenerator;
import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallRequest;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallStage;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallUsage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Adapts the provider-neutral application port to Spring AI.
 */
final class SpringAiEventMentionEmbeddingGenerator implements EventMentionEmbeddingGenerator {

    private final EmbeddingModel embeddingModel;
    private final EmbeddingGeneratorDescriptor descriptor;
    private final PaidCallGate paidCalls;

    SpringAiEventMentionEmbeddingGenerator(EmbeddingModel embeddingModel, EventEmbeddingProperties properties) {
        this(embeddingModel, properties, PaidCallGate.disabled());
    }

    SpringAiEventMentionEmbeddingGenerator(
            EmbeddingModel embeddingModel, EventEmbeddingProperties properties, PaidCallGate paidCalls) {
        this.embeddingModel = Objects.requireNonNull(embeddingModel, "embeddingModel must not be null");
        Objects.requireNonNull(properties, "properties must not be null");
        this.paidCalls = Objects.requireNonNull(paidCalls, "paidCalls must not be null");
        this.descriptor = new EmbeddingGeneratorDescriptor(
                properties.provider(), properties.model(), properties.modelVersion(), properties.expectedDimensions());
    }

    @Override
    public EmbeddingGeneratorDescriptor descriptor() {
        return descriptor;
    }

    @Override
    public List<Float> generate(String input) {
        return generateWithUsage(input).vector();
    }

    /** Calls the model through {@code call} rather than {@code embed}, which drops the provider usage (REL-32). */
    @Override
    public GeneratedEmbedding generateWithUsage(String input) {
        if (input == null || input.isBlank()) {
            throw new IllegalArgumentException("input must not be blank");
        }
        EmbeddingResponse response;
        try {
            var request = new PaidCallRequest(
                    PaidCallStage.EMBEDDING,
                    fingerprint(input),
                    1,
                    1,
                    "EMBEDDING",
                    descriptor.provider(),
                    descriptor.model(),
                    PaidCallRequest.inputUpperBound(input));
            response = paidCalls.call(
                    request,
                    () -> {
                        BenchmarkDispatchFence.admit(BenchmarkDispatchFence.Stage.EMBEDDING, 0);
                        return embeddingModel.call(new EmbeddingRequest(List.of(input), null));
                    },
                    SpringAiEventMentionEmbeddingGenerator::paidUsage);
        } catch (BenchmarkDispatchFence.BenchmarkDispatchClosedException closed) {
            throw closed;
        } catch (PaidBudgetBlockedException blocked) {
            throw blocked;
        } catch (RuntimeException failure) {
            throw new EmbeddingUnavailableException(failure);
        }
        response = Objects.requireNonNull(response, "embedding model returned null");
        var first =
                response.getResults().isEmpty() ? null : response.getResults().getFirst();
        var generated =
                Objects.requireNonNull(first == null ? null : first.getOutput(), "embedding model returned null");
        var result = new ArrayList<Float>(generated.length);
        for (var value : generated) {
            result.add(value);
        }
        var usage =
                response.getMetadata() == null ? null : response.getMetadata().getUsage();
        // Spring AI reports a missing provider usage as EmptyUsage (all zero): that is unknown, not zero.
        var known = usage != null && !(usage instanceof EmptyUsage);
        if (known) {
            BenchmarkDispatchFence.recordUsage(Math.max(0, usage.getPromptTokens()), 0);
        } else {
            BenchmarkDispatchFence.recordUnknownUsage();
        }
        return new GeneratedEmbedding(List.copyOf(result), known ? usage.getPromptTokens() : null);
    }

    private static PaidCallUsage paidUsage(EmbeddingResponse response) {
        var usage = response == null || response.getMetadata() == null
                ? null
                : response.getMetadata().getUsage();
        if (usage == null || usage instanceof EmptyUsage) {
            return new PaidCallUsage(null, null, null);
        }
        return new PaidCallUsage(asLong(usage.getPromptTokens()), 0L, 0L);
    }

    private static Long asLong(Number value) {
        return value == null ? null : value.longValue();
    }

    private String fingerprint(String input) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(descriptor.provider().getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(descriptor.modelVersion().getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is not available", failure);
        }
    }
}
