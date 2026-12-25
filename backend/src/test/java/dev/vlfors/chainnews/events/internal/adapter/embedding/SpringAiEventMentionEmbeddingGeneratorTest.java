package dev.vlfors.chainnews.events.internal.adapter.embedding;

import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallRequest;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallUsage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;

import java.time.Duration;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SpringAiEventMentionEmbeddingGeneratorTest {

    @Test
    void delegatesToSpringAiAndReturnsAnImmutableVector() {
        var model = mock(EmbeddingModel.class);
        when(model.call(ArgumentMatchers.any())).thenReturn(response(null));
        var generator = new SpringAiEventMentionEmbeddingGenerator(model, properties());

        var result = generator.generate("type: TEST");

        assertThat(result).containsExactly(0.1F, -0.2F);
        assertThat(generator.descriptor()).satisfies(descriptor -> {
            assertThat(descriptor.provider()).isEqualTo("ollama");
            assertThat(descriptor.model()).isEqualTo("embed-model");
            assertThat(descriptor.modelVersion()).isEqualTo("embed-model-v1");
            assertThat(descriptor.expectedDimensions()).isEqualTo(2);
        });
        verify(model)
                .call(ArgumentMatchers.argThat(
                        request -> request.getInstructions().equals(List.of("type: TEST"))));
    }

    @Test
    void reportsTheProviderInputTokensWhenAvailable() {
        var model = mock(EmbeddingModel.class);
        when(model.call(ArgumentMatchers.any())).thenReturn(response(new DefaultUsage(7, 0)));
        var generator = new SpringAiEventMentionEmbeddingGenerator(model, properties());

        var generated = generator.generateWithUsage("type: TEST");

        assertThat(generated.vector()).containsExactly(0.1F, -0.2F);
        assertThat(generated.inputTokens()).isEqualTo(7);
        when(model.call(ArgumentMatchers.any())).thenReturn(response(null));
        assertThat(generator.generateWithUsage("type: TEST").inputTokens()).isNull();
    }

    private static EmbeddingResponse response(Usage usage) {
        var metadata =
                usage == null ? new EmbeddingResponseMetadata() : new EmbeddingResponseMetadata("embed-model", usage);
        return new EmbeddingResponse(List.of(new Embedding(new float[] {0.1F, -0.2F}, 0)), metadata);
    }

    @Test
    void rejectsBlankInputBeforeCallingTheProvider() {
        var generator = new SpringAiEventMentionEmbeddingGenerator(mock(EmbeddingModel.class), properties());

        assertThatIllegalArgumentException()
                .isThrownBy(() -> generator.generate(" "))
                .withMessage("input must not be blank");
    }

    @Test
    void preservesBudgetBlockAsSchedulingInsteadOfMisreportingProviderUnavailability() {
        var generator =
                new SpringAiEventMentionEmbeddingGenerator(mock(EmbeddingModel.class), properties(), blockedGate());

        assertThatThrownBy(() -> generator.generate("type: TEST"))
                .isInstanceOf(PaidBudgetBlockedException.class)
                .hasMessageContaining("RUN_OUTPUT_TOKEN_LIMIT");
    }

    private static PaidCallGate blockedGate() {
        return new PaidCallGate() {
            @Override
            public boolean enabled() {
                return true;
            }

            @Override
            public <T> T call(PaidCallRequest request, Supplier<T> providerCall, Function<T, PaidCallUsage> usage) {
                throw new PaidBudgetBlockedException("RUN_OUTPUT_TOKEN_LIMIT");
            }
        };
    }

    private static EventEmbeddingProperties properties() {
        return new EventEmbeddingProperties(true, "ollama", "embed-model", "embed-model-v1", 2, Duration.ofSeconds(5));
    }
}
