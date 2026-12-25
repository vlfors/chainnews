package dev.vlfors.chainnews.llmbudget.internal.adapter.configuration;

import dev.vlfors.chainnews.llmbudget.admission.PaidCallStage;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaidBudgetPropertiesTest {
    @Test
    void globalDailyLimitIsIndependentFromRunAdmission() {
        var disabledDaily = properties(false, "openrouter|model|1|2|0.5");
        var enabledDaily = properties(true, "openrouter|model|1|2|0.5");

        assertThat(disabledDaily.enabled()).isTrue();
        assertThat(disabledDaily.manifest().globalDailyEnabled()).isFalse();
        assertThat(enabledDaily.manifest().globalDailyEnabled()).isTrue();
        assertThat(enabledDaily.manifest().stages()).containsKey(PaidCallStage.EXTRACTION);
        assertThat(enabledDaily.manifest().tokenReservationsEnabled()).isFalse();
        assertThat(enabledDaily
                        .manifest()
                        .stages()
                        .get(PaidCallStage.EXTRACTION)
                        .maxOutputTokensPerCall())
                .isEqualTo(16_384);
        assertThat(enabledDaily.manifest().stages().get(PaidCallStage.TERRA).maxOutputTokensPerCall())
                .isEqualTo(4_096);
    }

    @Test
    void frozenPricesAreExactProviderModelPairs() {
        var prices = PaidBudgetProperties.prices("openrouter|openai/gpt|1.25|2.50|0.25;groq|qwen|0|0|0");

        assertThat(prices).hasSize(2);
        assertThat(prices.values())
                .extracting(price -> price.outputPerMillion())
                .containsExactlyInAnyOrder(new BigDecimal("2.50"), BigDecimal.ZERO);
    }

    @Test
    void malformedOrDuplicatePriceFailsBeforeDispatch() {
        assertThatThrownBy(() -> PaidBudgetProperties.prices("openrouter|model|1|2"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PaidBudgetProperties.prices("openrouter|model|1|2|0;openrouter|model|1|2|0"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void usdOnlyModeRequiresTheSingleRunUsdFence() {
        var configured = properties(false, "openrouter|model|1|2|0.5", true, new BigDecimal("5"));

        assertThat(configured.manifest().usdOnlyMode()).isTrue();
        assertThatThrownBy(() -> properties(false, "openrouter|model|1|2|0.5", true, null)
                        .manifest())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("requires maxUsd");
    }

    private static PaidBudgetProperties properties(boolean globalDaily, String prices) {
        return properties(globalDaily, prices, false, new BigDecimal("5"));
    }

    private static PaidBudgetProperties properties(
            boolean globalDaily, String prices, boolean usdOnly, BigDecimal maxUsd) {
        return new PaidBudgetProperties(
                true,
                false,
                false,
                globalDaily,
                false,
                false,
                usdOnly,
                "UTC",
                Duration.ofMinutes(45),
                Duration.ofMinutes(5),
                24L,
                10L,
                10_000L,
                20_000L,
                1L,
                maxUsd,
                new BigDecimal("0.02"),
                100L,
                100_000L,
                20_000L,
                2L,
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                prices,
                new BigDecimal("0.01"),
                new BigDecimal("0.05"));
    }
}
