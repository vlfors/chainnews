package dev.vlfors.chainnews.causality.internal.adapter.observability;

import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Set;

/** Bounded-cardinality metrics: labels are enums, routes and versions, never IDs or text. */
@Component
class MicrometerCausalityTelemetry implements CausalityTelemetry {
    private static final Set<String> MODEL_HARD_BLOCK_CODES = Set.of(
            "ANALYSIS_NOT_FOUND",
            "STALE_BEFORE_DISPATCH",
            "STALE_BEFORE_PERSISTENCE",
            "PROVIDER_OUTCOME_UNKNOWN",
            "PROVIDER_RETRY_EXHAUSTED",
            "PROVIDER_RATE_LIMIT",
            "PROVIDER_NETWORK_UNREACHABLE",
            "PROVIDER_TLS_FAILURE",
            "PROVIDER_TIMEOUT",
            "PROVIDER_INVALID_RESPONSE",
            "PROVIDER_IO_FAILURE",
            "PROVIDER_FAILED",
            "SCHEMA_REPAIR_EXHAUSTED",
            "SEMANTIC_REPAIR_EXHAUSTED",
            "SEMANTIC_UNREPAIRABLE",
            "ADJUDICATOR_CAUSALITYCONTRACTEXCEPTION",
            "EVIDENCE_MISSING");

    private final MeterRegistry registry;

    MicrometerCausalityTelemetry(MeterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void lifecycleMessage(String outcome) {
        count("causal_candidate_lifecycle_messages", "outcome", outcome);
    }

    @Override
    public void manifest(String outcome) {
        count("causal_target_set_manifests", "outcome", outcome);
    }

    @Override
    public void binding(String outcome) {
        count("causal_hypothesis_bindings", "outcome", outcome);
    }

    @Override
    public void contextOutcome(String outcome) {
        count("causal_context_lookups", "outcome", outcome);
    }

    @Override
    public void temporalOutcome(String relation) {
        count("causal_temporal_outcomes", "relation", relation);
    }

    @Override
    public void gatedPair(String reason) {
        count("causal_no_llm_pairs", "reason", reason);
    }

    @Override
    public void analysisReason(String reason) {
        count(
                "causal_analysis_reasons",
                "reason",
                Set.of("NEW_PAIR", "RULES_CHANGED", "PAIR_CHANGED", "GROUP_CHANGED", "REUSED")
                                .contains(reason)
                        ? reason
                        : "OTHER");
    }

    @Override
    public void pairAnalysisReused() {
        count("causal_pair_analysis_reuse", "result", "hit");
    }

    @Override
    public void groupCacheHit() {
        count("causal_group_cache_hits", "result", "hit");
    }

    @Override
    public void validationFailure(String code) {
        count("causal_validation_failures", "code", code);
    }

    @Override
    public void qualityOutcome(String outcome) {
        count("causal_quality_outcomes", "outcome", outcome);
    }

    @Override
    public void staleBeforeCommit() {
        count("causal_stale_before_commit", "result", "fenced");
    }

    @Override
    public void modelReview(String tier, String outcome) {
        registry.counter("causal_model_reviews", "tier", tier, "outcome", outcome)
                .increment();
    }

    @Override
    public void modelEscalation(String fromTier, String toTier, String reason) {
        registry.counter("causal_model_escalations", "from_tier", fromTier, "to_tier", toTier, "reason", reason)
                .increment();
    }

    @Override
    public void modelHardBlock(String reason) {
        count("causal_model_hard_blocks", "reason", hardBlockReason(reason));
    }

    @Override
    public void modelReviewDispatch(String outcome) {
        count("causal_model_review_dispatch", "outcome", outcome);
    }

    @Override
    public void modelReviewQueueTransition(String state, int count) {
        registry.counter("causal_model_review_queue_transitions", "state", state)
                .increment(count);
    }

    @Override
    public void modelReviewProviderCall(
            String tier,
            String outcome,
            long latencyMillis,
            Integer inputTokens,
            Integer outputTokens,
            Long cachedInputTokens,
            Double estimatedCostUsd) {
        registry.counter("causal_model_review_calls", "tier", tier, "outcome", outcome)
                .increment();
        Timer.builder("causal_model_review_latency")
                .tag("tier", tier)
                .register(registry)
                .record(Duration.ofMillis(latencyMillis));
        if (inputTokens != null)
            reviewSummary("causal_model_review_input_tokens", tier).record(inputTokens);
        if (outputTokens != null)
            reviewSummary("causal_model_review_output_tokens", tier).record(outputTokens);
        if (cachedInputTokens != null)
            reviewSummary("causal_model_review_cached_input_tokens", tier).record(cachedInputTokens);
        if (estimatedCostUsd != null)
            reviewSummary("causal_model_review_estimated_cost_usd", tier).record(estimatedCostUsd);
    }

    @Override
    public void conclusion(String analysisVersion, String route, String conclusion) {
        registry.counter(
                        "causal_assessment_conclusions",
                        "analysis_version",
                        analysisVersion,
                        "route",
                        route,
                        "conclusion",
                        conclusion)
                .increment();
    }

    @Override
    public void batch(
            String route,
            String status,
            int targets,
            int pairs,
            int events,
            int evidence,
            long estimatedInputTokens,
            double dedupRatio) {
        registry.counter("causal_batches", "route", route, "status", status).increment();
        summary("causal_batch_targets", route).record(targets);
        summary("causal_batch_pairs", route).record(pairs);
        summary("causal_batch_unique_events", route).record(events);
        summary("causal_batch_evidence", route).record(evidence);
        summary("causal_batch_estimated_input_tokens", route).record(estimatedInputTokens);
        summary("causal_batch_dedup_ratio", route).record(dedupRatio);
    }

    @Override
    public void providerCall(
            String route,
            String outcome,
            long latencyMillis,
            Integer inputTokens,
            Integer outputTokens,
            Long cachedInputTokens) {
        registry.counter("causal_llm_calls", "route", route, "outcome", outcome).increment();
        Timer.builder("causal_llm_latency")
                .tag("route", route)
                .register(registry)
                .record(Duration.ofMillis(latencyMillis));
        if (inputTokens != null) summary("causal_llm_input_tokens", route).record(inputTokens);
        if (outputTokens != null) summary("causal_llm_output_tokens", route).record(outputTokens);
        if (cachedInputTokens != null)
            summary("causal_llm_cached_input_tokens", route).record(cachedInputTokens);
    }

    private static String hardBlockReason(String reason) {
        if (reason == null) return "OTHER";
        if (MODEL_HARD_BLOCK_CODES.contains(reason)) return reason;
        // Audit codes can carry model-supplied text or evidence identifiers.
        if (reason.startsWith("SCHEMA:")) return "SCHEMA_DETAIL";
        if (reason.startsWith("SEMANTIC:")) return "SEMANTIC_DETAIL";
        if (reason.startsWith("ADJUDICATOR_")) return "ADJUDICATOR_FAILURE";
        return "OTHER";
    }

    private void count(String name, String tag, String value) {
        registry.counter(name, tag, value).increment();
    }

    private DistributionSummary summary(String name, String route) {
        return DistributionSummary.builder(name).tag("route", route).register(registry);
    }

    private DistributionSummary reviewSummary(String name, String tier) {
        return DistributionSummary.builder(name).tag("tier", tier).register(registry);
    }
}
