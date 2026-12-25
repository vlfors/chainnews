package dev.vlfors.chainnews;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class OpenCausalDecisionBackfillMigrationIT {
    private static PostgreSQLContainer postgres;

    @BeforeAll
    static void startDatabase() {
        postgres = new PostgreSQLContainer(TestcontainersConfiguration.POSTGRES_IMAGE);
        postgres.start();
    }

    @AfterAll
    static void stopDatabase() {
        postgres.stop();
    }

    @Test
    void backfillsExistingOpenDecisionsIntoTheProductionValidationOutbox() {
        var dataSource = dataSource();
        migrate(dataSource, "open_decision_backfill", "80");
        var jdbc = JdbcClient.create(dataSource);
        var analysisId = UUID.randomUUID();
        var hypothesisId = UUID.randomUUID();
        var reviewId = UUID.randomUUID();
        persistDecision(jdbc, analysisId, hypothesisId, reviewId);

        migrate(dataSource, "open_decision_backfill", null);

        var event = jdbc.sql("""
                SELECT aggregate_id, aggregate_version, topic, correlation_id, causation_id,
                       status, payload::text AS payload
                FROM outbox_events
                WHERE aggregate_type='OPEN_CAUSAL_DECISION'
                  AND event_type='causal-open-decision.completed'
                  AND aggregate_id=:analysis
                """)
                .param("analysis", analysisId)
                .query((row, number) -> new BackfilledEvent(
                        row.getObject("aggregate_id", UUID.class),
                        row.getLong("aggregate_version"),
                        row.getString("topic"),
                        row.getObject("correlation_id", UUID.class),
                        row.getObject("causation_id", UUID.class),
                        row.getString("status"),
                        row.getString("payload")))
                .single();
        assertThat(event.aggregateId()).isEqualTo(analysisId);
        assertThat(event.aggregateVersion()).isEqualTo(1L);
        assertThat(event.topic()).isEqualTo("causal-open-decision.completed.v1");
        assertThat(event.correlationId()).isEqualTo(hypothesisId);
        assertThat(event.causationId()).isEqualTo(reviewId);
        assertThat(event.status()).isEqualTo("PENDING");
        assertThat(event.payload()).contains(analysisId.toString(), hypothesisId.toString(), reviewId.toString());
    }

    private static void persistDecision(JdbcClient jdbc, UUID analysisId, UUID hypothesisId, UUID reviewId) {
        var sourceSnapshot = "1".repeat(64);
        var targetSnapshot = "2".repeat(64);
        var sourceMaterial = "3".repeat(64);
        var targetMaterial = "4".repeat(64);
        var hypothesisMaterial = "5".repeat(64);
        var proposition = "6".repeat(64);
        var dossier = "7".repeat(64);
        endpoint(jdbc, sourceSnapshot, sourceMaterial, UUID.randomUUID(), UUID.randomUUID());
        endpoint(jdbc, targetSnapshot, targetMaterial, UUID.randomUUID(), UUID.randomUUID());
        jdbc.sql("""
                INSERT INTO causal_open_hypothesis_versions(
                    hypothesis_id,hypothesis_version,material_fingerprint,
                    source_endpoint_snapshot_fingerprint,target_endpoint_snapshot_fingerprint,
                    proposition_fingerprint,initial_origin,snapshot,registered_at)
                VALUES (:hypothesis,1,:material,:source,:target,:proposition,'EXPLICIT_PROPOSITION',
                    jsonb_build_object('hypothesisId',:hypothesis,'hypothesisVersion',1,
                        'materialFingerprint',:material),now())
                """)
                .param("hypothesis", hypothesisId)
                .param("material", hypothesisMaterial)
                .param("source", sourceSnapshot)
                .param("target", targetSnapshot)
                .param("proposition", proposition)
                .update();
        jdbc.sql("""
                INSERT INTO causal_open_hypothesis_assessments(
                    analysis_id,hypothesis_id,hypothesis_version,paid_work_key,input_fingerprint,
                    assessment,provider_call,completed_at)
                VALUES (:analysis,:hypothesis,1,:paid,:input,'{}','{}',now())
                """)
                .param("analysis", analysisId)
                .param("hypothesis", hypothesisId)
                .param("paid", "8".repeat(64))
                .param("input", "9".repeat(64))
                .update();
        jdbc.sql("""
                INSERT INTO causal_open_model_review_work(
                    review_id,analysis_id,hypothesis_id,hypothesis_version,tier,status,
                    attempt_count,available_at,registered_at,completed_at)
                VALUES (:review,:analysis,:hypothesis,1,'TERRA','COMPLETED',0,now(),now(),now())
                """)
                .param("review", reviewId)
                .param("analysis", analysisId)
                .param("hypothesis", hypothesisId)
                .update();
        jdbc.sql("""
                INSERT INTO causal_open_model_reviews(
                    review_id,analysis_id,tier,dossier_fingerprint,verdict,latency_ms,completed_at)
                VALUES (:review,:analysis,'TERRA',:dossier,'{}',0,now())
                """)
                .param("review", reviewId)
                .param("analysis", analysisId)
                .param("dossier", dossier)
                .update();
        jdbc.sql("""
                INSERT INTO causal_open_decisions(
                    analysis_id,hypothesis_id,authoritative_tier,outcome,relation_type,publishable,
                    publication_reason,dossier_fingerprint,decided_at)
                VALUES (:analysis,:hypothesis,'TERRA','LLM_ACCEPT','CONTRIBUTES_TO',true,
                    'PUBLISHABLE',:dossier,now())
                """)
                .param("analysis", analysisId)
                .param("hypothesis", hypothesisId)
                .param("dossier", dossier)
                .update();
    }

    private static void endpoint(JdbcClient jdbc, String snapshot, String material, UUID endpointId, UUID eventId) {
        jdbc.sql("""
                INSERT INTO causal_endpoint_snapshots(
                    snapshot_fingerprint,material_fingerprint,endpoint_id,endpoint_kind,event_id,snapshot,created_at)
                VALUES (:snapshot,:material,:endpoint,'EVENT',:event,
                    jsonb_build_object('materialFingerprint',:material,'endpointId',:endpoint,'kind','EVENT'),now())
                """)
                .param("snapshot", snapshot)
                .param("material", material)
                .param("endpoint", endpointId)
                .param("event", eventId)
                .update();
    }

    private static DataSource dataSource() {
        return new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private static void migrate(DataSource dataSource, String schema, String target) {
        var configuration = Flyway.configure().dataSource(dataSource).schemas(schema);
        if (target != null) configuration.target(target);
        configuration.load().migrate();
        ((DriverManagerDataSource) dataSource).setSchema(schema);
    }

    private record BackfilledEvent(
            UUID aggregateId,
            long aggregateVersion,
            String topic,
            UUID correlationId,
            UUID causationId,
            String status,
            String payload) {}
}
