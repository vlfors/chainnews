package dev.vlfors.chainnews.candidates.internal.adapter.observability;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class MicrometerCandidateSearchTelemetryTest {

    @Test
    void anchorSelectionsKeepTheirOwnReasonLabel() {
        var registry = new SimpleMeterRegistry();
        var telemetry = new MicrometerCandidateSearchTelemetry(registry, mock(JdbcClient.class));

        telemetry.pairsEvaluated("SELECTED", "PROVISIONAL_ANCHOR", 2);
        telemetry.pairsEvaluated("SELECTED", "ANCHOR_GROUP", 1);
        telemetry.pairsEvaluated("SELECTED", "UNKNOWN_REASON", 1);

        assertThat(count(registry, "PROVISIONAL_ANCHOR")).isEqualTo(2);
        assertThat(count(registry, "ANCHOR_GROUP")).isEqualTo(1);
        assertThat(count(registry, "OTHER")).isEqualTo(1);
    }

    @Test
    void selectedDiscoveryChannelsExposeBoundedChannelAndVersionTags() {
        var registry = new SimpleMeterRegistry();
        var telemetry = new MicrometerCandidateSearchTelemetry(registry, mock(JdbcClient.class));

        telemetry.selectedChannel("PROPOSITION", "proposition-v3", 2);
        telemetry.selectedChannel("UNBOUNDED", "invalid/version", 1);

        assertThat(registry.get("candidates_discovery_channel_selected_total")
                        .tag("channel", "PROPOSITION")
                        .tag("version", "proposition-v3")
                        .counter()
                        .count())
                .isEqualTo(2);
        assertThat(registry.get("candidates_discovery_channel_selected_total")
                        .tag("channel", "OTHER")
                        .tag("version", "other")
                        .counter()
                        .count())
                .isEqualTo(1);
    }

    private static double count(SimpleMeterRegistry registry, String reason) {
        return registry.get("candidate_pairs_evaluated_total")
                .tag("status", "SELECTED")
                .tag("reason", reason)
                .counter()
                .count();
    }
}
