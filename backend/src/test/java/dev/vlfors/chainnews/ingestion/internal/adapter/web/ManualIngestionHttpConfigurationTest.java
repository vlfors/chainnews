package dev.vlfors.chainnews.ingestion.internal.adapter.web;

import dev.vlfors.chainnews.ingestion.internal.application.FetchNews;
import dev.vlfors.chainnews.ingestion.internal.application.IngestArticle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ManualIngestionHttpConfigurationTest {

    private static final String MANUAL_HTTP_ENABLED = "CHAINNEWS_INGESTION_MANUAL_HTTP_ENABLED";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(NewsIngestionController.class, ArticleIngestionController.class)
            .withBean(FetchNews.class, () -> mock(FetchNews.class))
            .withBean(IngestArticle.class, () -> mock(IngestArticle.class));

    @Test
    void manualHttpIsOffByDefaultOutsideLocal() {
        contextRunner
                .withPropertyValues("spring.profiles.active=openrouter")
                .run(context -> assertThat(context)
                        .doesNotHaveBean(NewsIngestionController.class)
                        .doesNotHaveBean(ArticleIngestionController.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod", "production", "local,prod", "local,production"})
    void productionProfilesOverrideExplicitOptIn(String profiles) {
        contextRunner
                .withPropertyValues("spring.profiles.active=" + profiles, MANUAL_HTTP_ENABLED + "=true")
                .run(context -> assertThat(context)
                        .doesNotHaveBean(NewsIngestionController.class)
                        .doesNotHaveBean(ArticleIngestionController.class));
    }

    @Test
    void localProfileEnablesManualHttpByDefault() {
        contextRunner
                .withPropertyValues("spring.profiles.active=local")
                .run(context -> assertThat(context)
                        .hasSingleBean(NewsIngestionController.class)
                        .hasSingleBean(ArticleIngestionController.class));
    }

    @Test
    void manualHttpCanBeDisabledLocally() {
        contextRunner
                .withPropertyValues("spring.profiles.active=local", MANUAL_HTTP_ENABLED + "=false")
                .run(context -> assertThat(context)
                        .doesNotHaveBean(NewsIngestionController.class)
                        .doesNotHaveBean(ArticleIngestionController.class));
    }

    @Test
    void manualHttpCanBeEnabledOutsideProductionWithoutLocalProfile() {
        contextRunner
                .withPropertyValues("spring.profiles.active=openrouter", MANUAL_HTTP_ENABLED + "=true")
                .run(context -> assertThat(context)
                        .hasSingleBean(NewsIngestionController.class)
                        .hasSingleBean(ArticleIngestionController.class));
    }
}
