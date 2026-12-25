package dev.vlfors.chainnews;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.util.ClassUtils;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class ProductionAdminRoutesTest {
    private static final Class<?>[] ADMIN_COMPONENTS = Stream.of(
                    "llmbudget.internal.adapter.web.PaidRunAdminController",
                    "llmbudget.internal.adapter.web.PaidRunAdminSecurityConfiguration",
                    "events.internal.adapter.web.ArticleReextractionAdminController",
                    "events.internal.adapter.web.ArticleReextractionAdminSecurityConfiguration",
                    "ingestion.internal.adapter.outbox.OutboxSecurityConfiguration",
                    "validation.internal.adapter.web.LlmRelationRevocationAdminSecurityConfiguration",
                    "validation.internal.adapter.web.ShadowCausalDecisionAdminSecurityConfiguration",
                    "ingestion.internal.adapter.outbox.OutboxOperationsController")
            .map(name -> ClassUtils.resolveClassName(
                    "dev.vlfors.chainnews." + name, ProductionAdminRoutesTest.class.getClassLoader()))
            .toArray(Class<?>[]::new);

    @ParameterizedTest
    @ValueSource(strings = {"prod", "production"})
    void optedInAdminComponentsAreAbsentUnderProductionProfiles(String productionProfile) {
        new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("local", productionProfile))
                .withUserConfiguration(ADMIN_COMPONENTS)
                .withPropertyValues(
                        "chainnews.paid-budget.enabled=true",
                        "chainnews.paid-budget.admin-enabled=true",
                        "chainnews.events.extraction.enabled=true",
                        "chainnews.events.extraction.reextraction-admin.enabled=true",
                        "chainnews.validation.llm-revocation-admin.enabled=true",
                        "chainnews.validation.shadow-promotion-admin.enabled=true",
                        "chainnews.ingestion.outbox.requeue-enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    for (var component : ADMIN_COMPONENTS) {
                        assertThat(context).doesNotHaveBean(component);
                    }
                });
    }
}
