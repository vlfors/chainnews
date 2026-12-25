package dev.vlfors.chainnews.causality.internal.adapter.configuration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class CausalityPropertiesTest {
    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(PropertiesConfiguration.class);

    @Test
    void defaultsToExplicitOptInAndShadowMode() {
        runner.run(context -> assertThat(context.getBean(CausalityProperties.class))
                .satisfies(properties -> {
                    assertThat(properties.adjudicationEnabled()).isFalse();
                    assertThat(properties.adjudicationShadowMode()).isTrue();
                    assertThat(properties.adjudicationProductionEdgesEnabled()).isFalse();
                    assertThat(properties.maxPairsPerBatch()).isEqualTo(6);
                }));
    }

    @Test
    void smallProviderBatchesMaySplitAWiderCandidatePool() {
        runner.withPropertyValues("chainnews.causality.max-pairs-per-batch=3")
                .run(context -> context.getBean(CausalityProperties.class).validate(20));
    }

    @Test
    void enabledAdjudicationFailsValidationWithoutExplicitRoutes() {
        runner.withPropertyValues("chainnews.causality.adjudication-enabled=true")
                .run(context -> assertThatIllegalStateException()
                        .isThrownBy(
                                () -> context.getBean(CausalityProperties.class).validate(20))
                        .withMessageContaining("explicit Terra and Sol model routes"));
    }

    @Test
    void legacyPremiumOrTerraRouteCannotImplicitlyBindAnotherRole() {
        runner.withPropertyValues(
                        "chainnews.causality.adjudication-enabled=true",
                        "chainnews.causality.premium-model-route=legacy-premium",
                        "chainnews.causality.terra-model-route=test-terra")
                .run(context -> {
                    var properties = context.getBean(CausalityProperties.class);
                    assertThat(properties.solModelRoute()).isEmpty();
                    assertThatIllegalStateException()
                            .isThrownBy(() -> properties.validate(20))
                            .withMessageContaining("explicit Terra and Sol model routes");
                });
    }

    @Test
    void acceptsExplicitRoutesAndNonNegativeCostRates() {
        runner.withPropertyValues(
                        "chainnews.causality.adjudication-enabled=true",
                        "chainnews.causality.terra-model-route=test-terra",
                        "chainnews.causality.sol-model-route=test-sol",
                        "chainnews.causality.terra-input-cost-per-million-usd=0.25",
                        "chainnews.causality.sol-output-cost-per-million-usd=1.5")
                .run(context -> {
                    var properties = context.getBean(CausalityProperties.class);
                    properties.validate(20);
                    assertThat(properties.terraInputCostPerMillionUsd()).isEqualTo(0.25);
                    assertThat(properties.solOutputCostPerMillionUsd()).isEqualTo(1.5);
                });
    }

    @Test
    void refusesToDisableShadowModeWithoutSecondProductionGate() {
        runner.withPropertyValues(
                        "chainnews.causality.adjudication-enabled=true",
                        "chainnews.causality.adjudication-shadow-mode=false",
                        "chainnews.causality.terra-model-route=test-terra",
                        "chainnews.causality.sol-model-route=test-sol")
                .run(context -> assertThatIllegalStateException()
                        .isThrownBy(
                                () -> context.getBean(CausalityProperties.class).validate(20))
                        .withMessageContaining("production-edges gate"));
    }

    @Test
    void allowsProductionEdgesOnlyWithBothExplicitSwitches() {
        runner.withPropertyValues(
                        "chainnews.causality.adjudication-enabled=true",
                        "chainnews.causality.adjudication-shadow-mode=false",
                        "chainnews.causality.adjudication-production-edges-enabled=true",
                        "chainnews.causality.terra-model-route=test-terra",
                        "chainnews.causality.sol-model-route=test-sol",
                        "chainnews.causality.adjudication-daily-budget-usd=5",
                        "chainnews.causality.terra-input-cost-per-million-usd=0.25",
                        "chainnews.causality.terra-output-cost-per-million-usd=2",
                        "chainnews.causality.sol-input-cost-per-million-usd=1.25",
                        "chainnews.causality.sol-output-cost-per-million-usd=10")
                .run(context -> context.getBean(CausalityProperties.class).validate(20));
    }

    @Test
    void budgetIsDisabledByDefaultAndEmptyValueMeansNoCap() {
        runner.run(
                context -> assertThat(context.getBean(CausalityProperties.class).adjudicationDailyBudgetUsd())
                        .isNull());
        runner.withPropertyValues("chainnews.causality.adjudication-daily-budget-usd=")
                .run(context -> assertThat(
                                context.getBean(CausalityProperties.class).adjudicationDailyBudgetUsd())
                        .isNull());
    }

    @Test
    void productionEdgesCanUseTheSharedRunBudgetWithoutADailyBudget() {
        runner.withPropertyValues(
                        "chainnews.causality.adjudication-enabled=true",
                        "chainnews.causality.adjudication-shadow-mode=false",
                        "chainnews.causality.adjudication-production-edges-enabled=true",
                        "chainnews.causality.terra-model-route=test-terra",
                        "chainnews.causality.sol-model-route=test-sol")
                .run(context -> context.getBean(CausalityProperties.class).validate(20));
    }

    @Test
    void budgetWithoutCostRatesCannotMeasureSpend() {
        runner.withPropertyValues(
                        "chainnews.causality.adjudication-daily-budget-usd=5",
                        "chainnews.causality.terra-input-cost-per-million-usd=0.25")
                .run(context -> assertThatIllegalStateException()
                        .isThrownBy(
                                () -> context.getBean(CausalityProperties.class).validate(20))
                        .withMessageContaining("non-zero Terra and Sol token cost rates"));
    }

    @Test
    void analysisBudgetIsOffByDefaultAndNeedsLunaRates() {
        runner.run(
                context -> assertThat(context.getBean(CausalityProperties.class).analysisDailyBudgetUsd())
                        .isNull());
        runner.withPropertyValues("chainnews.causality.analysis-daily-budget-usd=3")
                .run(context -> assertThatIllegalStateException()
                        .isThrownBy(
                                () -> context.getBean(CausalityProperties.class).validate(20))
                        .withMessageContaining("non-zero Luna token cost rates"));
        runner.withPropertyValues(
                        "chainnews.causality.analysis-daily-budget-usd=3",
                        "chainnews.causality.luna-input-cost-per-million-usd=0.5",
                        "chainnews.causality.luna-output-cost-per-million-usd=2")
                .run(context -> assertThat(
                                context.getBean(CausalityProperties.class).analysisDailyBudgetUsd())
                        .isEqualTo(3.0));
        runner.withPropertyValues("chainnews.causality.analysis-daily-budget-usd=0")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void rejectsNonPositiveBudget() {
        runner.withPropertyValues("chainnews.causality.adjudication-daily-budget-usd=0")
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("chainnews.causality.adjudication-daily-budget-usd=-1")
                .run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(CausalityProperties.class)
    static class PropertiesConfiguration {}
}
