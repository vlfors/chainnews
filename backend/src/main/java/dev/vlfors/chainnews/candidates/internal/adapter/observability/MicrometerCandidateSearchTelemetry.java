package dev.vlfors.chainnews.candidates.internal.adapter.observability;

import dev.vlfors.chainnews.candidates.internal.application.generation.CandidateRemovalReason;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSearchTelemetry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Set;

@Component
class MicrometerCandidateSearchTelemetry implements CandidateSearchTelemetry {
    private static final Set<String> OUTCOMES =
            Set.of("APPLIED", "AUDIT_ONLY", "STALE", "DUPLICATE", "REPLACED", "NO_CHANGE", "FAILED", "FENCED");
    private static final Set<String> EMPTY_POOL_STAGES =
            Set.of("TARGET_MISSING_TIME", "NO_ANCHORS", "NO_SHARED_SOURCES", "SQL_PREFILTER", "POLICY");
    private static final Set<String> PAIR_STATUS = Set.of("SELECTED", "NOT_SELECTED", "INELIGIBLE");
    private static final Set<String> REASONS = Set.of(
            "ELIGIBLE",
            "SELF_PAIR",
            "INCONSISTENT_EVENT",
            "PROVISIONAL_IDENTITY",
            "UNKNOWN_LIFECYCLE",
            "SOURCE_LIFECYCLE",
            "TARGET_LIFECYCLE",
            "MISSING_TIME",
            "TIME_GRANULARITY",
            "SOURCE_AFTER_TARGET",
            "MISSING_SOURCE_END",
            "OUTSIDE_TIME_WINDOW",
            "INCOMPATIBLE_TYPE",
            "NO_SHARED_ENTITY",
            // REL-31 / REL-43: selections through an issuer bridge or a provisional entity.
            "ANCHOR_GROUP",
            "PROVISIONAL_ANCHOR",
            "PROPOSITION",
            "UNKNOWN_TIME",
            "PROPOSITION_LIMIT",
            "PROPOSITION_SOURCE_FACTS_MISSING",
            "IMPACT_EXPOSURE",
            "IMPACT_EXPOSURE_LIMIT",
            "IMPACT_NO_CLASS_OVERLAP",
            "IMPACT_SELF_PAIR",
            "IMPACT_INCONSISTENT_EVENT",
            "IMPACT_SOURCE_FACTS_MISSING",
            "PROPOSITION_PENDING_BINDING",
            "PENDING_PROPOSITION_LIMIT",
            "PENDING_SELF_PAIR",
            "PENDING_INCONSISTENT_EVENT",
            "PENDING_SOURCE_FACTS_MISSING",
            CandidateRemovalReason.EVENT_FACTS_CHANGED,
            CandidateRemovalReason.RANK_DISPLACED,
            CandidateRemovalReason.NO_LONGER_ELIGIBLE,
            CandidateRemovalReason.CONFIG_CHANGED,
            CandidateRemovalReason.SEARCH_VERSION_CHANGED);
    private static final Set<String> REFRESH_OUTCOMES =
            Set.of("requested", "skipped_already_dirty", "skipped_newer_manifest", "manifest_published");

    private final MeterRegistry registry;
    private final JdbcClient jdbc;

    MicrometerCandidateSearchTelemetry(MeterRegistry registry, JdbcClient jdbc) {
        this.registry = registry;
        this.jdbc = jdbc;
        Gauge.builder("candidate_dirty_targets", jdbc, MicrometerCandidateSearchTelemetry::dirtyTargets)
                .description("Targets whose dirty revision is still ahead of the processed revision")
                .register(registry);
        Gauge.builder("candidate_config_targets_remaining", jdbc, MicrometerCandidateSearchTelemetry::configRemaining)
                .description("Targets whose applied config fingerprint differs from the current snapshot")
                .register(registry);
    }

    @Override
    public void projection(String outcome) {
        afterCommit(counter("candidate_event_projection_total", "outcome", label(outcome, OUTCOMES))::increment);
    }

    @Override
    public void impactedTargets(int count) {
        if (count <= 0) return;
        afterCommit(() -> counter("candidate_impacted_targets_total").increment(count));
    }

    @Override
    public void searchRun(String outcome) {
        afterCommit(counter("candidate_search_runs_total", "outcome", label(outcome, OUTCOMES))::increment);
    }

    @Override
    public void pairsEvaluated(String status, String reason, long count) {
        if (count <= 0) return;
        var meter = counter(
                "candidate_pairs_evaluated_total",
                "status",
                label(status, PAIR_STATUS),
                "reason",
                label(reason, REASONS));
        afterCommit(() -> meter.increment(count));
    }

    @Override
    public void poolSize(String stage, int size) {
        var summary = DistributionSummary.builder("candidate_pool_size")
                .tag("stage", "before".equals(stage) ? "before" : "after")
                .register(registry);
        afterCommit(() -> summary.record(size));
    }

    @Override
    public void emptyPool(String stage) {
        afterCommit(counter("candidate_empty_pool_total", "stage", label(stage, EMPTY_POOL_STAGES))::increment);
    }

    @Override
    public void poolTruncated() {
        afterCommit(counter("candidate_pool_truncated_total")::increment);
    }

    @Override
    public void selectedSize(int size) {
        var summary = DistributionSummary.builder("candidate_selected_size").register(registry);
        afterCommit(() -> summary.record(size));
    }

    @Override
    public void activated() {
        afterCommit(counter("causal_candidates_activated_total")::increment);
    }

    @Override
    public void invalidated(String reason) {
        afterCommit(counter("causal_candidates_invalidated_total", "reason", label(reason, REASONS))::increment);
    }

    @Override
    public void duplicateMessage() {
        afterCommit(counter("candidate_messages_duplicate_total")::increment);
    }

    @Override
    public void selected(String origin, long count) {
        if (count <= 0) return;
        afterCommit(() -> counter(
                        "candidates_selected",
                        "origin",
                        label(
                                origin,
                                Set.of(
                                        "SEARCH",
                                        "ARTICLE_CLAIM",
                                        "SEARCH+ARTICLE_CLAIM",
                                        "PROPOSITION",
                                        "UNKNOWN_TIME",
                                        "IMPACT_EXPOSURE",
                                        "SEARCH+IMPACT_EXPOSURE",
                                        "ARTICLE_CLAIM+IMPACT_EXPOSURE",
                                        "SEARCH+ARTICLE_CLAIM+IMPACT_EXPOSURE",
                                        "PROPOSITION+IMPACT_EXPOSURE",
                                        "UNKNOWN_TIME+IMPACT_EXPOSURE",
                                        "PROPOSITION_PENDING_BINDING",
                                        "PROPOSITION_PENDING_BINDING+IMPACT_EXPOSURE")))
                .increment(count));
    }

    @Override
    public void selectedChannel(String channel, String version, long count) {
        if (count <= 0) return;
        var safeChannel = label(channel, Set.of("ANCHOR", "PROPOSITION", "IMPACT_EXPOSURE"));
        var safeVersion = version != null && version.matches("[a-z0-9-]{1,100}") ? version : "other";
        afterCommit(() -> counter(
                        "candidates_discovery_channel_selected_total", "channel", safeChannel, "version", safeVersion)
                .increment(count));
    }

    @Override
    public void deadLetter() {
        afterCommit(counter("candidate_messages_dlt_total")::increment);
    }

    @Override
    public void fencedWorker() {
        afterCommit(counter("candidate_config_fenced_workers")::increment);
    }

    @Override
    public void auditRowsDeleted(int count) {
        if (count <= 0) return;
        afterCommit(() -> counter("candidate_audit_rows_deleted_total").increment(count));
    }

    @Override
    public void targetRefresh(String outcome) {
        afterCommit(counter("candidate_target_refresh_total", "outcome", label(outcome, REFRESH_OUTCOMES))::increment);
    }

    private Counter counter(String name, String... tags) {
        return Counter.builder(name).tags(tags).register(registry);
    }

    private static String label(String value, Set<String> allowed) {
        return value != null && allowed.contains(value) ? value : "OTHER";
    }

    private static double dirtyTargets(JdbcClient jdbc) {
        return jdbc.sql("""
                SELECT count(*) FROM candidate_target_state
                WHERE dirty_revision > processed_revision
                """).query(Long.class).single();
    }

    private static double configRemaining(JdbcClient jdbc) {
        return jdbc.sql("""
                SELECT count(*) FROM candidate_target_state
                WHERE applied_config_fingerprint IS DISTINCT FROM (
                    SELECT config_fingerprint FROM candidate_configuration_state WHERE singleton
                )
                """).query(Long.class).single();
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }
}
