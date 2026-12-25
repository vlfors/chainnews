package dev.vlfors.chainnews.events.internal.adapter.observability;

import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EventResolutionReadinessIndicatorTest {

    @Test
    void extractionWithoutEmbeddingsIsDown() {
        var health = new EventResolutionReadinessIndicator(true, false, true).health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("reasons", List.of("EMBEDDING_DISABLED"));
    }

    @Test
    void extractionWithoutResolutionMessagingIsDown() {
        assertThat(EventResolutionReadinessIndicator.problems(true, true, false))
                .containsExactly("RESOLUTION_MESSAGING_DISABLED");
        assertThat(EventResolutionReadinessIndicator.problems(true, false, false))
                .containsExactly("EMBEDDING_DISABLED", "RESOLUTION_MESSAGING_DISABLED");
    }

    @Test
    void fullPipelineOrNoExtractionIsUp() {
        assertThat(new EventResolutionReadinessIndicator(true, true, true)
                        .health()
                        .getStatus())
                .isEqualTo(Status.UP);
        assertThat(new EventResolutionReadinessIndicator(false, false, false)
                        .health()
                        .getStatus())
                .isEqualTo(Status.UP);
    }
}
