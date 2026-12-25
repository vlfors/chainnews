package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class TerraModelRoutingConfigurationTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TerraModelRoutingConfiguration.class)
            .withBean(PaidCallGate.class, PaidCallGate::disabled)
            .withPropertyValues(
                    "spring.profiles.active=openrouter",
                    "chainnews.causality.terra-routing.enabled=true",
                    "chainnews.causality.terra-routing.groq-api-key=test-groq",
                    "chainnews.causality.terra-routing.groq-model=test-groq-model",
                    "chainnews.causality.terra-routing.cloudflare-account-id=test-account",
                    "chainnews.causality.terra-routing.cloudflare-api-token=test-cloudflare",
                    "chainnews.causality.terra-routing.cloudflare-model=test-cloudflare-model",
                    "chainnews.causality.terra-routing.openrouter-model=openai/gpt-5.6-luna");

    @Test
    void buildsTheProviderChainWithoutNetworkCalls() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(TerraModelRoutingConfiguration.TerraRoutingChatModelFactory.class);
            assertThat(context.getBean(TerraModelRoutingProperties.class).cloudflareApiBaseUrl())
                    .isEqualTo("https://api.cloudflare.com/client/v4/accounts/test-account/ai/v1");
            assertThat(context.getBean(TerraModelRoutingProperties.class).openrouterModel())
                    .isEqualTo("openai/gpt-5.6-luna");
        });
    }

    @Test
    void acceptsAnOptionalCloudflareRoute() {
        contextRunner
                .withPropertyValues(
                        "chainnews.causality.terra-routing.cloudflare-account-id=",
                        "chainnews.causality.terra-routing.cloudflare-api-token=")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void failsFastWhenTheFinalProviderModelIsMissing() {
        contextRunner
                .withPropertyValues("chainnews.causality.terra-routing.openrouter-model=")
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .hasMessageContaining("CHAINNEWS_TERRA_OPENROUTER_MODEL"));
    }
}
