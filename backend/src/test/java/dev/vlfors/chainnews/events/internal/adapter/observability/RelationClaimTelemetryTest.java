package dev.vlfors.chainnews.events.internal.adapter.observability;

import dev.vlfors.chainnews.events.internal.application.extraction.RejectedRelationClaim;
import dev.vlfors.chainnews.events.internal.application.extraction.RelationClaim;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RelationClaimTelemetryTest {

    @Test
    void countsClaimsByKindAndAttributionAndKeepsLabelsOnClosedSets() {
        var registry = new SimpleMeterRegistry();
        var telemetry = new RelationClaimTelemetry(registry);
        var claim = new RelationClaim(
                0,
                1,
                RelationClaim.Kind.EXPLICIT,
                "triggered",
                RelationClaim.Attribution.AUTHOR,
                null,
                false,
                false,
                null,
                List.of(new RelationClaim.Evidence("P001", "triggered")));

        telemetry.extracted(
                List.of(claim, claim),
                List.of(
                        new RejectedRelationClaim(2, "QUOTE_NOT_IN_SEGMENT"),
                        new RejectedRelationClaim(3, "SOMETHING_NEW")));
        telemetry.link("SELF_PAIR");
        telemetry.link("SURPRISE");

        assertThat(registry.get("relation_claims_extracted")
                        .tags("kind", "EXPLICIT", "attribution", "AUTHOR")
                        .counter()
                        .count())
                .isEqualTo(2);
        assertThat(registry.get("relation_claims_rejected")
                        .tag("reason", "QUOTE_NOT_IN_SEGMENT")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("relation_claims_rejected")
                        .tag("reason", "OTHER")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("relation_claim_links")
                        .tag("status", "SELF_PAIR")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("relation_claim_links")
                        .tag("status", "OTHER")
                        .counter()
                        .count())
                .isEqualTo(1);
    }
}
