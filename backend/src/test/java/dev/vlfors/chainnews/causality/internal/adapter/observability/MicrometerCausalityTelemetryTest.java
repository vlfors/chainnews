package dev.vlfors.chainnews.causality.internal.adapter.observability;

import dev.vlfors.chainnews.causality.internal.application.analysis.ReviewSchemaException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MicrometerCausalityTelemetryTest {
    @Test
    void groupsVariableHardBlockDetailsIntoBoundedReasonTags() {
        var registry = new SimpleMeterRegistry();
        var telemetry = new MicrometerCausalityTelemetry(registry);
        var metric = "causal_model_hard_blocks";

        new ReviewSchemaException(List.of("unknown externalFieldOne", "unknown externalFieldTwo"))
                .codes()
                .forEach(telemetry::modelHardBlock);
        telemetry.modelHardBlock("SEMANTIC:invalid-id:evidence-one");
        telemetry.modelHardBlock("SEMANTIC:invalid-id:evidence-two");
        telemetry.modelHardBlock("unexpected diagnostic one");
        telemetry.modelHardBlock("unexpected diagnostic two");

        assertThat(registry.find(metric).counters()).hasSize(4);
        assertThat(registry.get(metric)
                        .tag("reason", "SCHEMA_REPAIR_EXHAUSTED")
                        .counter()
                        .count())
                .isOne();
        assertThat(registry.get(metric).tag("reason", "SCHEMA_DETAIL").counter().count())
                .isEqualTo(2);
        assertThat(registry.get(metric)
                        .tag("reason", "SEMANTIC_DETAIL")
                        .counter()
                        .count())
                .isEqualTo(2);
        assertThat(registry.get(metric).tag("reason", "OTHER").counter().count())
                .isEqualTo(2);
    }

    @Test
    void recordsStage2BatchCallConclusionAndGateMetricsWithBoundedTags() {
        var registry = new SimpleMeterRegistry();
        var telemetry = new MicrometerCausalityTelemetry(registry);

        telemetry.batch("STANDARD", "COMPLETED", 3, 9, 7, 7, 4_000, 0.4);
        telemetry.providerCall("STANDARD", "success", 900, 3_500, 600, 1_000L);
        telemetry.conclusion("causal-analysis-v2", "STANDARD", "SUPPORTED");
        telemetry.gatedPair("TEMPORAL_INCOMPATIBLE");
        telemetry.groupCacheHit();
        telemetry.staleBeforeCommit();

        assertThat(registry.get("causal_batches")
                        .tags("route", "STANDARD", "status", "COMPLETED")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("causal_batch_pairs")
                        .tag("route", "STANDARD")
                        .summary()
                        .totalAmount())
                .isEqualTo(9);
        assertThat(registry.get("causal_llm_calls")
                        .tags("route", "STANDARD", "outcome", "success")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("causal_llm_latency")
                        .tag("route", "STANDARD")
                        .timer()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("causal_llm_cached_input_tokens")
                        .tag("route", "STANDARD")
                        .summary()
                        .totalAmount())
                .isEqualTo(1_000);
        assertThat(registry.get("causal_assessment_conclusions")
                        .tags("analysis_version", "causal-analysis-v2", "route", "STANDARD", "conclusion", "SUPPORTED")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("causal_no_llm_pairs")
                        .tag("reason", "TEMPORAL_INCOMPATIBLE")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("causal_group_cache_hits").counter().count()).isEqualTo(1);
        assertThat(registry.get("causal_stale_before_commit").counter().count()).isEqualTo(1);
        // No identifier may become a label value: cardinality stays bounded by codes and versions.
        assertThat(registry.getMeters())
                .allSatisfy(meter -> assertThat(meter.getId().getTags())
                        .noneMatch(tag -> tag.getValue().matches("[0-9a-f]{8}-[0-9a-f]{4}-.*")));
    }

    @Test
    void recordsBoundedReviewRoutingUsageAndCostMetrics() {
        var registry = new SimpleMeterRegistry();
        var telemetry = new MicrometerCausalityTelemetry(registry);

        telemetry.modelReview("TERRA", "LLM_ACCEPT");
        telemetry.modelEscalation("LUNA", "TERRA", "TEMPORAL_INDETERMINATE");
        telemetry.modelHardBlock("EVIDENCE_MISSING");
        telemetry.modelReviewProviderCall("TERRA", "success", 125, 1_000, 200, 50L, 0.0012);

        assertThat(registry.get("causal_model_reviews")
                        .tags("tier", "TERRA", "outcome", "LLM_ACCEPT")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("causal_model_escalations")
                        .tags("from_tier", "LUNA", "to_tier", "TERRA", "reason", "TEMPORAL_INDETERMINATE")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("causal_model_hard_blocks")
                        .tag("reason", "EVIDENCE_MISSING")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("causal_model_review_latency")
                        .tag("tier", "TERRA")
                        .timer()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("causal_model_review_input_tokens")
                        .tag("tier", "TERRA")
                        .summary()
                        .totalAmount())
                .isEqualTo(1_000);
        assertThat(registry.get("causal_model_review_estimated_cost_usd")
                        .tag("tier", "TERRA")
                        .summary()
                        .totalAmount())
                .isEqualTo(0.0012);
    }
}
