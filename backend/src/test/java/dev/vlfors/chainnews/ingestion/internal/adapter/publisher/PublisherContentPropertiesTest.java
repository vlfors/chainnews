package dev.vlfors.chainnews.ingestion.internal.adapter.publisher;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PublisherContentPropertiesTest {

    @Test
    void enablesPublisherFetchByDefault() {
        var properties = new PublisherContentProperties(null, null);

        assertThat(properties.enabledFor("future-source")).isTrue();
    }

    @Test
    void globalSwitchAppliesWhenSourceHasNoOverride() {
        var properties = new PublisherContentProperties(false, Map.of());

        assertThat(properties.enabledFor("future-source")).isFalse();
    }

    @Test
    void sourceSettingOverridesGlobalSwitch() {
        var properties = new PublisherContentProperties(false, Map.of("gnews", true, "google-news", false));

        assertThat(properties.enabledFor("gnews")).isTrue();
        assertThat(properties.enabledFor("google-news")).isFalse();
    }
}
