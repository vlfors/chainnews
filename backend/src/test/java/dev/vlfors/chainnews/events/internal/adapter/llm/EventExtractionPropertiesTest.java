package dev.vlfors.chainnews.events.internal.adapter.llm;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class EventExtractionPropertiesTest {

    @Test
    void suppliesSafeDefaultsWhileExtractionIsDisabled() {
        var properties = new EventExtractionProperties(null, null, null, null);

        assertThat(properties.enabled()).isFalse();
        assertThat(properties.model()).isEmpty();
        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(60));
        assertThat(properties.retries()).isEqualTo(2);
    }

    @Test
    void normalizesConfiguredValues() {
        var properties = new EventExtractionProperties(true, "  qwen2.5:7b  ", Duration.ofSeconds(30), 1);

        assertThat(properties.enabled()).isTrue();
        assertThat(properties.model()).isEqualTo("qwen2.5:7b");
        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(30));
        assertThat(properties.retries()).isEqualTo(1);
    }

    @Test
    void requiresAModelWhenExtractionIsEnabled() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new EventExtractionProperties(true, " ", Duration.ofSeconds(30), 1))
                .withMessage("model must not be blank when event extraction is enabled");
    }

    @Test
    void rejectsNonPositiveTimeoutAndNegativeRetries() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new EventExtractionProperties(false, null, Duration.ZERO, 0))
                .withMessage("timeout must be positive");

        assertThatIllegalArgumentException()
                .isThrownBy(() -> new EventExtractionProperties(false, null, Duration.ofSeconds(1), -1))
                .withMessage("retries must be greater than or equal to zero");
    }
}
