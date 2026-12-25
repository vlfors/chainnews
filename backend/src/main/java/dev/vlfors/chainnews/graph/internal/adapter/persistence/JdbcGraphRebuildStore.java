package dev.vlfors.chainnews.graph.internal.adapter.persistence;

import dev.vlfors.chainnews.graph.internal.application.port.GraphRebuildStore;
import dev.vlfors.chainnews.graph.internal.application.port.ReplayProgress.ReplayTarget;
import dev.vlfors.chainnews.graph.internal.application.rebuild.GraphRebuildLeaseException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Lease on the singleton {@code graph_projection_state} row. {@code rebuild_run_id} is the fencing
 * token and {@code updated_at} the heartbeat; a lease without a heartbeat for {@code leaseTimeout}
 * may be taken over by a new run, which marks the abandoned run FAILED. A REPLAYING run keeps the
 * token (so only it can turn readiness READY) but no longer blocks a new rebuild.
 */
@Repository
public class JdbcGraphRebuildStore implements GraphRebuildStore {
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final Duration leaseTimeout;

    public JdbcGraphRebuildStore(
            JdbcClient jdbc,
            ObjectMapper mapper,
            @Value("${chainnews.graph.rebuild.lease-timeout:PT10M}") Duration leaseTimeout) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.leaseTimeout = leaseTimeout;
    }

    @Override
    @Transactional
    public UUID acquire(Instant now) {
        var state = jdbc.sql("""
                SELECT readiness, rebuild_run_id, updated_at FROM graph_projection_state WHERE singleton FOR UPDATE
                """)
                .query((row, n) -> new State(
                        row.getString("readiness"),
                        row.getObject("rebuild_run_id", UUID.class),
                        row.getObject("updated_at", OffsetDateTime.class).toInstant()))
                .single();
        if ("REBUILDING".equals(state.readiness())) {
            if (!state.heartbeat().isBefore(now.minus(leaseTimeout))) {
                throw new GraphRebuildLeaseException("graph rebuild already running");
            }
            if (state.runId() != null) {
                jdbc.sql("""
                        UPDATE graph_rebuild_runs SET status='FAILED', error_code='LEASE_EXPIRED', finished_at=:at
                        WHERE run_id=:id AND status='RUNNING'
                        """).param("id", state.runId()).param("at", utc(now)).update();
            }
        }
        if ("REPLAYING".equals(state.readiness()) && state.runId() != null) {
            // The new run wipes the graph; the replaying run must never turn it READY.
            jdbc.sql("""
                    UPDATE graph_rebuild_runs SET status='FAILED', error_code='REPLAY_SUPERSEDED', finished_at=:at
                    WHERE run_id=:id AND status='REPLAYING'
                    """).param("id", state.runId()).param("at", utc(now)).update();
        }
        var runId = UUID.randomUUID();
        jdbc.sql("INSERT INTO graph_rebuild_runs(run_id, status, started_at) VALUES (:id, 'RUNNING', :at)")
                .param("id", runId)
                .param("at", utc(now))
                .update();
        jdbc.sql("""
                UPDATE graph_projection_state SET readiness='REBUILDING', rebuild_run_id=:id, updated_at=:at
                WHERE singleton
                """).param("id", runId).param("at", utc(now)).update();
        return runId;
    }

    @Override
    @Transactional
    public void recordExports(UUID runId, Exports exports, Instant at) {
        renewLease(runId, at);
        jdbc.sql("""
                UPDATE graph_rebuild_runs SET events_export_id=:eventsId, events_watermark=:eventsWatermark,
                    relations_export_id=:relationsId, relations_watermark=:relationsWatermark,
                    paths_export_id=:pathsId, paths_watermark=:pathsWatermark
                WHERE run_id=:id
                """)
                .param("eventsId", exports.eventsExportId())
                .param("eventsWatermark", exports.eventsWatermark())
                .param("relationsId", exports.relationsExportId())
                .param("relationsWatermark", exports.relationsWatermark())
                .param("pathsId", exports.pathsExportId())
                .param("pathsWatermark", exports.pathsWatermark())
                .param("id", runId)
                .update();
    }

    @Override
    @Transactional
    public void recordPage(UUID runId, Phase phase, int pageNumber, int itemCount, String pageFingerprint, Instant at) {
        renewLease(runId, at);
        jdbc.sql("""
                INSERT INTO graph_rebuild_pages(run_id, phase, page_number, item_count, page_fingerprint, projected_at)
                VALUES (:id, :phase, :page, :count, :fingerprint, :at)
                """)
                .param("id", runId)
                .param("phase", phase.name())
                .param("page", pageNumber)
                .param("count", itemCount)
                .param("fingerprint", pageFingerprint)
                .param("at", utc(at))
                .update();
    }

    @Override
    @Transactional
    public void startReplay(UUID runId, int events, int relations, ReplayTarget target, Instant at) {
        var moved = jdbc.sql("""
                UPDATE graph_projection_state SET readiness='REPLAYING', updated_at=:at
                WHERE singleton AND readiness='REBUILDING' AND rebuild_run_id=:id
                """).param("id", runId).param("at", utc(at)).update();
        if (moved != 1) throw new GraphRebuildLeaseException("graph rebuild lease was lost");
        jdbc.sql("""
                UPDATE graph_rebuild_runs SET status='REPLAYING', event_count=:events, relation_count=:relations,
                    replay_target=CAST(:target AS JSONB), replay_started_at=:at WHERE run_id=:id
                """)
                .param("events", events)
                .param("relations", relations)
                .param("target", mapper.writeValueAsString(new TreeMap<>(target.positions())))
                .param("at", utc(at))
                .param("id", runId)
                .update();
    }

    @Override
    public Optional<Replaying> replaying() {
        return jdbc.sql("""
                SELECT run.run_id, run.replay_target::text AS target, run.replay_started_at
                FROM graph_projection_state state JOIN graph_rebuild_runs run ON run.run_id = state.rebuild_run_id
                WHERE state.singleton AND state.readiness='REPLAYING'
                """)
                .query((row, n) -> new Replaying(
                        row.getObject("run_id", UUID.class),
                        new ReplayTarget(mapper.readValue(row.getString("target"), POSITIONS)),
                        row.getObject("replay_started_at", OffsetDateTime.class).toInstant()))
                .optional();
    }

    @Override
    @Transactional
    public boolean markReady(UUID runId, Instant at) {
        var released = jdbc.sql("""
                UPDATE graph_projection_state SET readiness='READY', rebuild_run_id=NULL,
                    last_success_at=:at, updated_at=:at
                WHERE singleton AND readiness='REPLAYING' AND rebuild_run_id=:id
                """).param("id", runId).param("at", utc(at)).update();
        if (released != 1) return false;
        jdbc.sql("UPDATE graph_rebuild_runs SET status='COMPLETED', finished_at=:at WHERE run_id=:id")
                .param("at", utc(at))
                .param("id", runId)
                .update();
        return true;
    }

    @Override
    @Transactional
    public void fail(UUID runId, String errorCode, Instant at) {
        jdbc.sql("""
                UPDATE graph_rebuild_runs SET status='FAILED', error_code=:code, finished_at=:at
                WHERE run_id=:id AND status='RUNNING'
                """)
                .param("code", errorCode)
                .param("at", utc(at))
                .param("id", runId)
                .update();
        jdbc.sql("""
                UPDATE graph_projection_state SET readiness='FAILED', rebuild_run_id=NULL, updated_at=:at
                WHERE singleton AND readiness='REBUILDING' AND rebuild_run_id=:id
                """).param("id", runId).param("at", utc(at)).update();
    }

    private void renewLease(UUID runId, Instant at) {
        var renewed = jdbc.sql("""
                UPDATE graph_projection_state SET updated_at=:at
                WHERE singleton AND readiness='REBUILDING' AND rebuild_run_id=:id
                """).param("id", runId).param("at", utc(at)).update();
        if (renewed != 1) throw new GraphRebuildLeaseException("graph rebuild lease was lost");
    }

    private static final TypeReference<Map<String, Long>> POSITIONS = new TypeReference<>() {};

    private static OffsetDateTime utc(Instant value) {
        return value.atOffset(ZoneOffset.UTC);
    }

    private record State(String readiness, UUID runId, Instant heartbeat) {}
}
