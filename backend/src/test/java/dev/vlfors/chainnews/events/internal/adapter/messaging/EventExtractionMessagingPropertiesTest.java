package dev.vlfors.chainnews.events.internal.adapter.messaging;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class EventExtractionMessagingPropertiesTest {

    @Test
    void suppliesBoundedProductionDefaults() {
        var messaging = new EventExtractionMessagingProperties(null, null, null);
        var deadLetter = new EventExtractionDeadLetterProperties(null, null);

        assertThat(messaging.topic()).isEqualTo("news.received");
        assertThat(messaging.consumerName()).isEqualTo("article-event-extraction-v1");
        assertThat(messaging.retryDelay()).isEqualTo(Duration.ofSeconds(5));
        assertThat(deadLetter.maxAttempts()).isEqualTo(10);
        assertThat(deadLetter.resolvedTopic("news.received")).isEqualTo("news.received.DLT");
    }

    @Test
    void rejectsInvalidRetryAndAttemptBounds() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new EventExtractionMessagingProperties(null, null, Duration.ZERO));
        assertThatIllegalArgumentException().isThrownBy(() -> new EventExtractionDeadLetterProperties(null, 0));
    }
}
