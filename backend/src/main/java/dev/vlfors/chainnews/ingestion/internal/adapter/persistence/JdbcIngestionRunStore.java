package dev.vlfors.chainnews.ingestion.internal.adapter.persistence;

import dev.vlfors.chainnews.ingestion.internal.application.IngestionAlreadyRunningException;
import dev.vlfors.chainnews.ingestion.internal.application.port.IngestionRunStore;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchFailure;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Types;
import java.time.Duration;
import java.util.UUID;

@Repository
public class JdbcIngestionRunStore implements IngestionRunStore {

    private static final Logger LOG = LoggerFactory.getLogger(JdbcIngestionRunStore.class);
    static final Duration DEFAULT_STALE_RUN_TIMEOUT = Duration.ofHours(2);

    private final JdbcClient jdbcClient;
    private final Duration staleRunTimeout;

    public JdbcIngestionRunStore(JdbcClient jdbcClient) {
        this(jdbcClient, DEFAULT_STALE_RUN_TIMEOUT);
    }

    /**
     * @param staleRunTimeout a RUNNING run older than this is treated as crashed and closed as FAILED; it must be
     *                        longer than the longest legitimate ingestion run
     */
    @Autowired
    public JdbcIngestionRunStore(
            JdbcClient jdbcClient, @Value("${chainnews.ingestion.stale-run-timeout:PT2H}") Duration staleRunTimeout) {
        if (staleRunTimeout.compareTo(Duration.ofMinutes(5)) < 0) {
            throw new IllegalArgumentException("stale-run-timeout must be at least 5 minutes");
        }
        this.jdbcClient = jdbcClient;
        this.staleRunTimeout = staleRunTimeout;
    }

    @Override
    @Transactional
    public UUID start(UUID sourceId, NewsQuery query, UUID correlationId) {
        recoverStaleRuns(sourceId);
        var runId = UUID.randomUUID();
        // The partial unique index allows one RUNNING run per source across all instances.
        var inserted = jdbcClient
                .sql("""
                        INSERT INTO ingestion_runs (
                            id,
                            correlation_id,
                            source_id,
                            query,
                            language,
                            country,
                            status,
                            started_at
                        )
                        VALUES (
                            :id,
                            :correlationId,
                            :sourceId,
                            :query,
                            :language,
                            :country,
                            'RUNNING',
                            CURRENT_TIMESTAMP
                        )
                        ON CONFLICT (source_id) WHERE status = 'RUNNING' DO NOTHING
                        """)
                .param("id", runId)
                .param("correlationId", correlationId)
                .param("sourceId", sourceId)
                .param("query", query.query())
                .param("language", query.language())
                .param("country", query.country())
                .update();
        if (inserted == 0) {
            throw new IngestionAlreadyRunningException(sourceId.toString());
        }
        return runId;
    }

    /** Closes runs of all sources left RUNNING by a crashed instance, so they do not look active after restart. */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverStaleRunsOnStartup() {
        try {
            var recovered = recoverStaleRuns(null);
            if (recovered > 0) {
                LOG.warn("Closed stale ingestion runs on startup count={} timeout={}", recovered, staleRunTimeout);
            }
        } catch (DataAccessException unavailable) {
            // Best effort: start() closes a stale run of its own source before every new run anyway.
            LOG.warn(
                    "Stale ingestion run recovery skipped on startup error={}",
                    unavailable.getClass().getSimpleName());
        }
    }

    /** @param sourceId one source, or {@code null} for all */
    int recoverStaleRuns(UUID sourceId) {
        return jdbcClient
                .sql("""
                        UPDATE ingestion_runs
                        SET status = 'FAILED',
                            finished_at = CURRENT_TIMESTAMP,
                            error_code = 'STALE_RUN_RECOVERED',
                            error_message = 'RUNNING longer than the stale-run timeout; treated as crashed'
                        WHERE status = 'RUNNING'
                          AND (CAST(:sourceId AS UUID) IS NULL OR source_id = CAST(:sourceId AS UUID))
                          AND started_at < CURRENT_TIMESTAMP - (:timeoutSeconds * INTERVAL '1 second')
                        """)
                .param("sourceId", sourceId)
                .param("timeoutSeconds", staleRunTimeout.toSeconds())
                .update();
    }

    @Override
    @Transactional
    public void recordFailure(UUID runId, NewsFetchFailure failure) {
        jdbcClient
                .sql("""
                        INSERT INTO article_deliveries (
                            id,
                            ingestion_run_id,
                            article_id,
                            provider_external_id,
                            original_url,
                            outcome,
                            received_at,
                            error_code,
                            error_message
                        )
                        VALUES (
                            :id,
                            :ingestionRunId,
                            NULL,
                            NULL,
                            :originalUrl,
                            'FAILED',
                            CURRENT_TIMESTAMP,
                            :errorCode,
                            :errorMessage
                        )
                        """)
                .param("id", UUID.randomUUID())
                .param("ingestionRunId", runId)
                .param("originalUrl", failure.location())
                .param("errorCode", failure.type().name())
                .param("errorMessage", failure.reason())
                .update();
    }

    @Override
    @Transactional
    public void complete(UUID runId, int discovered, int stored, int duplicates, int failed) {
        var status = failed == 0 ? "COMPLETED" : "PARTIALLY_COMPLETED";
        int updated = jdbcClient
                .sql("""
                        UPDATE ingestion_runs
                        SET status = :status,
                            discovered_count = :discovered,
                            stored_count = :stored,
                            duplicate_count = :duplicates,
                            failed_count = :failed,
                            finished_at = CURRENT_TIMESTAMP
                        WHERE id = :id
                          AND status = 'RUNNING'
                        """)
                .param("status", status)
                .param("discovered", discovered)
                .param("stored", stored)
                .param("duplicates", duplicates)
                .param("failed", failed)
                .param("id", runId)
                .update();
        requireRunningRun(updated, runId);
    }

    @Override
    @Transactional
    public void fail(UUID runId, Throwable failure) {
        int updated = jdbcClient
                .sql("""
                        UPDATE ingestion_runs
                        SET status = 'FAILED',
                            finished_at = CURRENT_TIMESTAMP,
                            error_code = :errorCode,
                            error_message = :errorMessage
                        WHERE id = :id
                          AND status = 'RUNNING'
                        """)
                .param("errorCode", limit(failure.getClass().getSimpleName(), 100))
                .param("errorMessage", failure.getMessage(), Types.VARCHAR)
                .param("id", runId)
                .update();
        requireRunningRun(updated, runId);
    }

    private void requireRunningRun(int updated, UUID runId) {
        if (updated != 1) {
            throw new IllegalStateException("Ingestion run is not running: " + runId);
        }
    }

    private String limit(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
