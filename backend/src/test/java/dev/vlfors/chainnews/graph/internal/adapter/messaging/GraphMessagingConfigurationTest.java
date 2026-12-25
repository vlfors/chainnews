package dev.vlfors.chainnews.graph.internal.adapter.messaging;

import dev.vlfors.chainnews.graph.internal.application.projection.GraphProjectionNotReadyException;
import org.junit.jupiter.api.Test;
import org.springframework.util.backoff.BackOffExecution;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class GraphMessagingConfigurationTest {
    private final GraphMessagingProperties properties = new GraphMessagingProperties(Duration.ofSeconds(5), 10, ".dlt");

    @Test
    void notReadyProjectionWaitsWithoutAttemptLimitInsteadOfDeadLettering() {
        var wrapped = new RuntimeException("listener failed", new GraphProjectionNotReadyException("REBUILDING"));

        var execution =
                GraphMessagingConfiguration.pausedBackOff(wrapped, properties).start();

        for (int attempt = 0; attempt < 1_000; attempt++) {
            assertThat(execution.nextBackOff()).isEqualTo(5_000L).isNotEqualTo(BackOffExecution.STOP);
        }
    }

    @Test
    void otherFailuresKeepBoundedDefaultBackOff() {
        assertThat(GraphMessagingConfiguration.pausedBackOff(new IllegalStateException("neo4j down"), properties))
                .isNull();
    }

    @Test
    void deadLetteredPayloadYieldsItsInboxMessageIdOnlyWhenReadable() {
        var mapper = new ObjectMapper();
        var id = UUID.randomUUID();

        assertThat(GraphMessagingConfiguration.messageId("{\"messageId\":\"" + id + "\"}", mapper))
                .contains(id);
        assertThat(GraphMessagingConfiguration.messageId("{\"messageId\":null}", mapper))
                .isEmpty();
        assertThat(GraphMessagingConfiguration.messageId("not json", mapper)).isEmpty();
        assertThat(GraphMessagingConfiguration.messageId("{\"messageId\":\"nope\"}", mapper))
                .isEmpty();
    }
}
