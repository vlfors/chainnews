package dev.vlfors.chainnews.ingestion.internal.adapter.configuration;

import dev.vlfors.chainnews.ingestion.internal.application.NewsSourceUnavailableException;
import dev.vlfors.chainnews.ingestion.internal.application.UnknownNewsSourceException;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceType;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PropertiesNewsSourceCatalogTest {

    @Test
    void exposesEnabledPollingAsApplicationSchedule() {
        var polling = new NewsSourcesProperties.PollingProperties(
                true,
                "0 0 3 * * *",
                "Europe/Moscow",
                List.of("energy markets", "bitcoin", " energy markets "),
                "en",
                "US");
        var source = new NewsSourcesProperties.SourceProperties(
                "Google News RSS", NewsSourceType.GOOGLE_NEWS_RSS, true, polling);
        var catalog = new PropertiesNewsSourceCatalog(new NewsSourcesProperties(Map.of("google-news", source)));

        assertThat(catalog.enabledSchedules()).singleElement().satisfies(schedule -> {
            assertThat(schedule.sourceCode()).isEqualTo("google-news");
            assertThat(schedule.cron()).isEqualTo("0 0 3 * * *");
            assertThat(schedule.zone()).isEqualTo(ZoneId.of("Europe/Moscow"));
            assertThat(schedule.queries())
                    .extracting(query -> query.query())
                    .containsExactly("energy markets", "bitcoin");
            assertThat(schedule.queries()).allSatisfy(query -> {
                assertThat(query.language()).isEqualTo("en");
                assertThat(query.country()).isEqualTo("US");
            });
        });
    }

    @Test
    void ignoresSourceWithDisabledPolling() {
        var polling = new NewsSourcesProperties.PollingProperties(
                false, "0 0 3 * * *", "Europe/Moscow", List.of("energy markets"), "en", "US");
        var source = new NewsSourcesProperties.SourceProperties(
                "Google News RSS", NewsSourceType.GOOGLE_NEWS_RSS, true, polling);
        var catalog = new PropertiesNewsSourceCatalog(new NewsSourcesProperties(Map.of("google-news", source)));

        assertThat(catalog.enabledSchedules()).isEmpty();
    }

    @Test
    void unavailableSourceCannotBeStartedAndIsNotScheduled() {
        var polling = new NewsSourcesProperties.PollingProperties(
                true, "0 */15 * * * *", "Europe/Moscow", List.of("technology"), "en", "US");
        var source = new NewsSourcesProperties.SourceProperties("GNews API", NewsSourceType.GNEWS_API, false, polling);
        var catalog = new PropertiesNewsSourceCatalog(new NewsSourcesProperties(Map.of("gnews", source)));

        assertThat(catalog.enabledSchedules()).isEmpty();
        assertThatThrownBy(() -> catalog.requireAvailable("gnews"))
                .isInstanceOf(NewsSourceUnavailableException.class)
                .hasMessageContaining("News source is unavailable in this deployment: gnews");
    }

    @Test
    void reportsUnknownSourceSeparatelyFromInvalidRequest() {
        var catalog = new PropertiesNewsSourceCatalog(new NewsSourcesProperties(Map.of()));

        assertThatThrownBy(() -> catalog.requireAvailable("missing-source"))
                .isInstanceOf(UnknownNewsSourceException.class)
                .hasMessageContaining("Unknown news source: missing-source");
    }
}
