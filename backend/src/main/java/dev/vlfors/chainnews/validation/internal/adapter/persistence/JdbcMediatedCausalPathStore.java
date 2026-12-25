package dev.vlfors.chainnews.validation.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathCompleted;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;
import dev.vlfors.chainnews.validation.internal.application.port.MediatedCausalPathStore;
import dev.vlfors.chainnews.validation.internal.application.port.MediatedCausalPathLifecyclePublisher;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.Types;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@ConditionalOnProperty(prefix = "chainnews.validation", name = "mediated-paths-enabled", havingValue = "true")
public class JdbcMediatedCausalPathStore implements MediatedCausalPathStore {
    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final MediatedCausalPathLifecyclePublisher publisher;
    private final JdbcPublicChainAdmission publication;

    public JdbcMediatedCausalPathStore(
            JdbcClient jdbc, ObjectMapper json, MediatedCausalPathLifecyclePublisher publisher) {
        this.jdbc = jdbc;
        this.json = json;
        this.publisher = publisher;
        this.publication = new JdbcPublicChainAdmission(jdbc);
    }

    @Override
    @Transactional
    public Outcome saveWorkflowPath(MediatedCausalPath path, List<CausalPathCompleted.Step> steps) {
        var outcome = save(path);
        if (outcome != Outcome.STALE && path.status() == MediatedCausalPath.Status.ACTIVE) {
            publication.admit(path, steps);
        }
        return outcome;
    }

    @Override
    @Transactional
    public Outcome save(MediatedCausalPath path) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('mediated-path:' || :id, 0))")
                .param("id", path.pathId().toString())
                .query((row, number) -> Boolean.TRUE)
                .single();
        var current = current(path.pathId());
        if (current.isPresent() && current.orElseThrow().pathVersion() >= path.pathVersion()) {
            var value = current.orElseThrow();
            return value.pathVersion() == path.pathVersion()
                            && value.materialFingerprint().equals(path.materialFingerprint())
                            && value.status().equals(path.status().name())
                    ? Outcome.UNCHANGED
                    : Outcome.STALE;
        }
        jdbc.sql("""
                INSERT INTO mediated_causal_path_versions(
                    path_id,path_version,source_event_id,target_event_id,mediation,status,
                    end_to_end_relation_id,end_to_end_relation_version,material_fingerprint,snapshot,recorded_at)
                VALUES (:pathId,:version,:source,:target,:mediation,:status,:relation,:relationVersion,:fingerprint,
                    CAST(:snapshot AS JSONB),:recordedAt)
                """)
                .param("pathId", path.pathId())
                .param("version", path.pathVersion())
                .param("source", path.sourceEventId())
                .param("target", path.targetEventId())
                .param("mediation", path.mediation().name())
                .param("status", path.status().name())
                .param("relation", path.endToEndRelationId(), Types.OTHER)
                .param("relationVersion", path.endToEndRelationVersion(), Types.BIGINT)
                .param("fingerprint", path.materialFingerprint())
                .param("snapshot", json.writeValueAsString(path))
                .param("recordedAt", path.recordedAt().atOffset(ZoneOffset.UTC))
                .update();
        jdbc.sql("""
                INSERT INTO mediated_causal_paths(
                    path_id,path_version,source_event_id,target_event_id,mediation,status,
                    end_to_end_relation_id,end_to_end_relation_version,material_fingerprint,updated_at)
                VALUES (:pathId,:version,:source,:target,:mediation,:status,:relation,:relationVersion,:fingerprint,:recordedAt)
                ON CONFLICT (path_id) DO UPDATE SET
                    path_version=EXCLUDED.path_version,source_event_id=EXCLUDED.source_event_id,
                    target_event_id=EXCLUDED.target_event_id,mediation=EXCLUDED.mediation,status=EXCLUDED.status,
                    end_to_end_relation_id=EXCLUDED.end_to_end_relation_id,
                    end_to_end_relation_version=EXCLUDED.end_to_end_relation_version,
                    material_fingerprint=EXCLUDED.material_fingerprint,updated_at=EXCLUDED.updated_at
                """)
                .param("pathId", path.pathId())
                .param("version", path.pathVersion())
                .param("source", path.sourceEventId())
                .param("target", path.targetEventId())
                .param("mediation", path.mediation().name())
                .param("status", path.status().name())
                .param("relation", path.endToEndRelationId(), Types.OTHER)
                .param("relationVersion", path.endToEndRelationVersion(), Types.BIGINT)
                .param("fingerprint", path.materialFingerprint())
                .param("recordedAt", path.recordedAt().atOffset(ZoneOffset.UTC))
                .update();
        publisher.pathChanged(path);
        return Outcome.APPLIED;
    }

    private Optional<Current> current(UUID pathId) {
        return jdbc.sql("""
                SELECT path_version,material_fingerprint,status
                FROM mediated_causal_paths WHERE path_id=:pathId
                """)
                .param("pathId", pathId)
                .query((row, number) -> new Current(
                        row.getLong("path_version"),
                        row.getString("material_fingerprint").strip(),
                        row.getString("status")))
                .optional();
    }

    private record Current(long pathVersion, String materialFingerprint, String status) {}
}
