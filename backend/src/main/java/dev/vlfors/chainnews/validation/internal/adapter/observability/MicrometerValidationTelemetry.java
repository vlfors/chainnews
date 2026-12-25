package dev.vlfors.chainnews.validation.internal.adapter.observability;

import dev.vlfors.chainnews.validation.internal.application.port.ValidationTelemetry;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Bounded-cardinality metrics: labels are enums, codes and versions, never IDs or text. */
@Component
class MicrometerValidationTelemetry implements ValidationTelemetry {
    private final MeterRegistry registry;
    private final DistributionSummary supportScore;

    MicrometerValidationTelemetry(MeterRegistry registry) {
        this.registry = registry;
        this.supportScore = DistributionSummary.builder("causal_policy_support_score")
                .description("Policy support score of decisions; not a probability")
                .tag("score_kind", "POLICY_SUPPORT_SCORE")
                .register(registry);
    }

    @Override
    public void inbox(String outcome) {
        registry.counter("causal_validation_inbox", "outcome", outcome).increment();
    }

    @Override
    public void revision(String outcome) {
        registry.counter("causal_decision_revisions", "outcome", "REVISED".equals(outcome) ? "REVISED" : "KEPT")
                .increment();
    }

    @Override
    public void hypothesis(String outcome) {
        registry.counter("relation_hypotheses", "outcome", outcome).increment();
    }

    @Override
    public void evidence(String status) {
        registry.counter("causal_validation_evidence", "status", status).increment();
    }

    @Override
    public void supportScore(double score) {
        supportScore.record(score);
    }

    @Override
    public void relation(String change) {
        registry.counter("event_relation_changes", "change", change).increment();
    }

    @Override
    public void staleGeneration() {
        registry.counter("causal_validation_stale_generation").increment();
    }

    @Override
    public void decision(String outcome, String reasonCode, String decisionPolicyVersion) {
        registry.counter(
                        "causal_decisions",
                        "outcome",
                        outcome,
                        "reason",
                        reasonCode,
                        "policy_version",
                        decisionPolicyVersion)
                .increment();
    }

    @Override
    public void verification(String section, String verdict, String reasonCode) {
        registry.counter("causal_verification_findings", "section", section, "verdict", verdict, "code", reasonCode)
                .increment();
    }

    @Override
    public void latency(long millis) {
        Timer.builder("causal_validation_latency").register(registry).record(Duration.ofMillis(millis));
    }
}
