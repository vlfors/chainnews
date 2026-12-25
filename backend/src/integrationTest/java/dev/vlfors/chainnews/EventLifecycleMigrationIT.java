package dev.vlfors.chainnews;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventLifecycleMigrationIT {

    private static final String BEFORE_LIFECYCLE = "11";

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
    void backfillsLifecycleFromMostAdvancedAssignedModality() {
        var dataSource = dataSource();
        migrate(dataSource, "backfill", BEFORE_LIFECYCLE);
        var jdbcClient = JdbcClient.create(dataSource);
        var runId = saveRun(jdbcClient);
        var planned = saveMention(jdbcClient, runId, 0, "PLANNED");
        var ongoing = saveMention(jdbcClient, runId, 1, "ONGOING");
        var plannedBeforeOngoing = saveMention(jdbcClient, runId, 2, "PLANNED");
        var detachedOccurred = saveMention(jdbcClient, runId, 3, "OCCURRED");
        var laterPlanned = saveMention(jdbcClient, runId, 4, "PLANNED");
        var plannedEvent = saveEvent(jdbcClient);
        var ongoingEvent = saveEvent(jdbcClient);
        var occurredEvent = saveEvent(jdbcClient);
        assign(jdbcClient, planned, plannedEvent, true);
        assign(jdbcClient, ongoing, ongoingEvent, true);
        assign(jdbcClient, plannedBeforeOngoing, ongoingEvent, true);
        assign(jdbcClient, detachedOccurred, occurredEvent, false);
        assign(jdbcClient, laterPlanned, occurredEvent, true);

        migrate(dataSource, "backfill", null);

        assertThat(lifecycle(jdbcClient, plannedEvent)).isEqualTo("PLANNED");
        assertThat(lifecycle(jdbcClient, ongoingEvent)).isEqualTo("ONGOING");
        assertThat(lifecycle(jdbcClient, occurredEvent))
                .as("a detached assignment never moves lifecycle back")
                .isEqualTo("OCCURRED");
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM event_mentions
                        WHERE id IN (:ids)
                        """)
                        .param("ids", List.of(planned, ongoing, plannedBeforeOngoing, detachedOccurred, laterPlanned))
                        .query(Long.class)
                        .single())
                .isEqualTo(5L);
        assertThatThrownBy(() -> jdbcClient.sql("""
                        UPDATE events
                        SET lifecycle_status = 'POSSIBLE'
                        WHERE id = :id
                        """).param("id", plannedEvent).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void stopsWhenEventHasNoReadableLifecycleSource() {
        var dataSource = dataSource();
        migrate(dataSource, "orphan", BEFORE_LIFECYCLE);
        var jdbcClient = JdbcClient.create(dataSource);
        var orphanEvent = saveEvent(jdbcClient);

        assertThatThrownBy(() -> migrate(dataSource, "orphan", null))
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("Cannot derive lifecycle_status")
                .hasMessageContaining(orphanEvent.toString());
    }

    private static DataSource dataSource() {
        return new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private static void migrate(DataSource dataSource, String schema, String target) {
        var configuration = Flyway.configure().dataSource(dataSource).schemas(schema);
        if (target != null) {
            configuration.target(target);
        }
        configuration.load().migrate();
        // Later JdbcClient calls must resolve unqualified tables in this schema.
        ((DriverManagerDataSource) dataSource).setSchema(schema);
    }

    private static UUID saveRun(JdbcClient jdbcClient) {
        var articleId = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO articles (
                            id, article_key, publisher, canonical_url, title,
                            content, content_fingerprint, language, published_at
                        )
                        VALUES (
                            :id, :articleKey, 'Migration test',
                            'https://migration.test/article', 'Acme plans Beta',
                            'Acme plans to acquire Beta.', :fingerprint, 'en',
                            TIMESTAMPTZ '2026-10-20T08:00:00Z'
                        )
                        """)
                .param("id", articleId)
                .param("articleKey", "a".repeat(64))
                .param("fingerprint", "b".repeat(64))
                .update();
        var runId = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO event_extraction_runs (
                            id, article_id, content_hash, segmenter_version,
                            extractor_version, prompt_version, schema_version,
                            model, mention_count, result
                        )
                        VALUES (
                            :id, :articleId, :contentHash, 'segmenter-v1',
                            'extractor-v1', 'prompt-v1', 'schema-v1',
                            'migration-model', 5, '{}'::jsonb
                        )
                        """)
                .param("id", runId)
                .param("articleId", articleId)
                .param("contentHash", "c".repeat(64))
                .update();
        return runId;
    }

    private static UUID saveMention(JdbcClient jdbcClient, UUID runId, int index, String modality) {
        var id = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO event_mentions (
                            id, extraction_run_id, mention_index, event_type,
                            statement, modality, arguments, event_time, evidence
                        )
                        VALUES (
                            :id, :runId, :index, 'ACQUISITION',
                            'Acme acquires Beta.', :modality, '[]'::jsonb,
                            '{}'::jsonb, '[{}]'::jsonb
                        )
                        """)
                .param("id", id)
                .param("runId", runId)
                .param("index", index)
                .param("modality", modality)
                .update();
        return id;
    }

    private static UUID saveEvent(JdbcClient jdbcClient) {
        var id = UUID.randomUUID();
        jdbcClient.sql("""
                        INSERT INTO events (id, canonical_type, canonical_constraints)
                        VALUES (:id, 'ACQUISITION', '{}'::jsonb)
                        """).param("id", id).update();
        return id;
    }

    private static void assign(JdbcClient jdbcClient, UUID mentionId, UUID eventId, boolean active) {
        jdbcClient
                .sql("""
                        INSERT INTO event_mention_assignments (
                            id, mention_id, event_id, assignment_version,
                            resolution_policy_version, active, superseded_at
                        )
                        VALUES (
                            :id, :mentionId, :eventId, 1, 'resolution-v1',
                            :active,
                            CASE WHEN :active THEN NULL ELSE CURRENT_TIMESTAMP END
                        )
                        """)
                .param("id", UUID.randomUUID())
                .param("mentionId", mentionId)
                .param("eventId", eventId)
                .param("active", active)
                .update();
    }

    private static String lifecycle(JdbcClient jdbcClient, UUID eventId) {
        return jdbcClient
                .sql("SELECT lifecycle_status FROM events WHERE id = :id")
                .param("id", eventId)
                .query(String.class)
                .single();
    }
}
