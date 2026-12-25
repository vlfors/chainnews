package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.adapter.configuration.CandidateSearchProperties;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSearchTelemetry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@Component
@ConditionalOnProperty(prefix = "chainnews.candidates", name = "enabled", havingValue = "true", matchIfMissing = true)
public class CandidateAuditRetention {
    private final JdbcClient jdbc;
    private final CandidateSearchProperties properties;
    private final CandidateSearchTelemetry telemetry;

    CandidateAuditRetention(JdbcClient jdbc, CandidateSearchProperties properties, CandidateSearchTelemetry telemetry) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.telemetry = telemetry;
    }

    @Scheduled(cron = "${chainnews.candidates.retention-cron:0 15 3 * * *}")
    public int deleteExpiredDetails() {
        var cutoff = OffsetDateTime.now(ZoneOffset.UTC).minus(properties.auditRetention());
        var deleted = jdbc.sql("""
                DELETE FROM candidate_selection_results result
                USING candidate_search_runs run
                WHERE result.run_id = run.run_id AND run.created_at < :cutoff
                  AND NOT EXISTS (
                      SELECT 1 FROM candidate_target_state state WHERE state.active_run_id = run.run_id
                  )
                  AND NOT EXISTS (
                      SELECT 1 FROM causal_candidates candidate
                      WHERE candidate.evaluation_run_id = run.run_id AND candidate.status = 'ACTIVE'
                  )
                """).param("cutoff", cutoff).update();
        telemetry.auditRowsDeleted(deleted);
        return deleted;
    }
}
