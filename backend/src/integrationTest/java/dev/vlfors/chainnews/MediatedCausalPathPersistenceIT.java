package dev.vlfors.chainnews;

import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPathReader;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveMediatedCausalPathExport;
import dev.vlfors.chainnews.validation.internal.application.port.MediatedCausalPathStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "chainnews.validation.mediated-paths-enabled=true")
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class MediatedCausalPathPersistenceIT {
    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private MediatedCausalPathStore paths;

    @Autowired
    private MediatedCausalPathReader reader;

    @Autowired
    private ActiveMediatedCausalPathExport export;

    @Test
    void persistsVersionedMixedBasisPathWithoutPublishingACompressedRelation() {
        var source = new UUID(0, 130_001);
        var target = new UUID(0, 130_002);
        event(source);
        event(target);
        var relationCount = count("event_relations");
        var pathId = UUID.randomUUID();
        var active = path(pathId, 1, source, target, MediatedCausalPath.Status.ACTIVE);

        assertThat(paths.save(active)).isEqualTo(MediatedCausalPathStore.Outcome.APPLIED);
        assertThat(paths.save(active)).isEqualTo(MediatedCausalPathStore.Outcome.UNCHANGED);
        assertThat(reader.find(pathId)).contains(active);
        assertThat(reader.findVersion(pathId, 1)).contains(active);
        assertThat(reader.findActiveBetween(source, target)).containsExactly(active);
        assertThat(count("event_relations")).isEqualTo(relationCount);
        assertThat(count("mediated_causal_path_versions")).isEqualTo(1);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM outbox_events
                WHERE aggregate_type='MEDIATED_CAUSAL_PATH' AND aggregate_id=:id
                  AND event_type='mediated-causal-path.changed' AND aggregate_version=1
                """).param("id", pathId).query(Long.class).single()).isOne();

        var handle = export.open();
        try {
            var page = export.read(handle.exportId(), null, 10);
            assertThat(page.items()).contains(active);
            assertThat(page.pageFingerprint()).hasSize(64);
            assertThat(page.nextCursor()).isNull();
        } finally {
            export.close(handle.exportId());
        }

        var revoked = path(pathId, 2, source, target, MediatedCausalPath.Status.REVOKED);
        assertThat(paths.save(revoked)).isEqualTo(MediatedCausalPathStore.Outcome.APPLIED);
        assertThat(reader.find(pathId)).contains(revoked);
        assertThat(reader.findVersion(pathId, 1)).contains(active);
        assertThat(reader.findActiveBetween(source, target)).isEmpty();
        assertThat(count("event_relations")).isEqualTo(relationCount);
        assertThat(count("mediated_causal_path_versions")).isEqualTo(2);
    }

    private MediatedCausalPath path(
            UUID pathId, long version, UUID source, UUID target, MediatedCausalPath.Status status) {
        var first = new MediatedCausalPath.Step(
                1,
                "SOURCE",
                "LIQUIDITY_CHANNEL",
                MediatedCausalPath.Proposition.capture(
                        "CONTRIBUTES_TO", "POSITIVE", "OCCURRED", "Source pressure reduced market liquidity"),
                List.of("case-evidence-130"),
                MediatedCausalPath.Basis.CASE_EVIDENCE);
        var second = new MediatedCausalPath.Step(
                2,
                "LIQUIDITY_CHANNEL",
                "TARGET",
                MediatedCausalPath.Proposition.capture(
                        "CONTRIBUTES_TO", "POSITIVE", "POSSIBLE", "Reduced liquidity may amplify the target move"),
                List.of(),
                MediatedCausalPath.Basis.HYPOTHESIZED);
        return MediatedCausalPath.capture(
                pathId,
                version,
                source,
                target,
                MediatedCausalPath.Mediation.MEDIATED,
                status,
                List.of(first, second),
                Instant.parse("2026-11-17T10:00:00Z").plusSeconds(version));
    }

    private void event(UUID id) {
        jdbc.sql("""
                INSERT INTO events(id,canonical_type,canonical_constraints,membership_version,lifecycle_status)
                VALUES (:id,'OTHER','{}'::jsonb,1,'OCCURRED') ON CONFLICT (id) DO NOTHING
                """).param("id", id).update();
    }

    private long count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
    }
}
