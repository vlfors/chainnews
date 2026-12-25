package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.assignments.EventAssignmentState;
import dev.vlfors.chainnews.events.internal.application.assignment.MentionAssignmentChange;
import dev.vlfors.chainnews.events.internal.application.port.MentionAssignmentLedger;
import dev.vlfors.chainnews.ingestion.internal.adapter.outbox.KafkaOutboxPublisher;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Real-broker recovery proof for the REL-109 assignment outbox/inbox boundary. */
@SpringBootTest(
        properties = {"chainnews.ingestion.outbox.poll-interval=1h", "chainnews.ingestion.outbox.initial-delay=1h"})
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class EventAssignmentKafkaRecoveryIT {
    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private MentionAssignmentLedger assignments;

    @Autowired
    private KafkaOutboxPublisher outboxPublisher;

    @Test
    void committedAssignmentSurvivesThePublisherBoundaryAndPostAckRedeliveryIsANoOp() {
        var fixture = fixture();
        var correlationId = UUID.randomUUID();
        var recorded = assignments.record(new MentionAssignmentChange(
                fixture.mentionId(),
                EventAssignmentState.ASSIGNED,
                Optional.of(fixture.eventId()),
                "KAFKA_RECOVERY_IT",
                "event-assignment-policy-v3",
                correlationId,
                UUID.randomUUID()));

        assertThat(recorded.changed()).isTrue();
        var messageId = jdbc.sql("""
                        SELECT event_id FROM outbox_events
                        WHERE aggregate_id = :mentionId
                          AND event_type = 'event-mention-assignment.changed'
                        """)
                .param("mentionId", fixture.mentionId())
                .query(UUID.class)
                .single();
        assertThat(outboxStatus(messageId)).isEqualTo("PENDING");
        assertThat(projectedVersion(fixture.mentionId())).isZero();

        assertThat(outboxPublisher.publishAvailable()).isEqualTo(1);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(outboxStatus(messageId)).isEqualTo("PUBLISHED");
            assertThat(projectedVersion(fixture.mentionId())).isEqualTo(1L);
            assertThat(inboxCount(messageId)).isEqualTo(1L);
        });

        // Broker acknowledgement may win the race against recording PUBLISHED. Re-open the same
        // committed row as lease recovery would after a process restart and deliver it again.
        jdbc.sql("""
                        UPDATE outbox_events
                        SET status = 'PENDING', published_at = NULL, available_at = CURRENT_TIMESTAMP,
                            locked_until = NULL, lock_token = NULL
                        WHERE event_id = :id
                        """).param("id", messageId).update();
        assertThat(outboxPublisher.publishAvailable()).isEqualTo(1);

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(outboxStatus(messageId)).isEqualTo("PUBLISHED");
            assertThat(projectedVersion(fixture.mentionId())).isEqualTo(1L);
            assertThat(inboxCount(messageId)).isEqualTo(1L);
            assertThat(jdbc.sql("SELECT attempt_count FROM outbox_events WHERE event_id = :id")
                            .param("id", messageId)
                            .query(Integer.class)
                            .single())
                    .isEqualTo(2);
        });
    }

    private Fixture fixture() {
        var articleId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO articles (
                            id, article_key, publisher, canonical_url, title, content,
                            content_fingerprint, language, published_at, processing_state
                        ) VALUES (
                            :id, :articleKey, 'Assignment recovery fixture', :url,
                            'Assignment recovery', 'A grounded event was reported.',
                            :fingerprint, 'en', :publishedAt, 'PROCESSING'
                        )
                        """)
                .param("id", articleId)
                .param("articleKey", hash("article:" + articleId))
                .param("url", "https://assignment-recovery.test/" + articleId)
                .param("fingerprint", hash("content:" + articleId))
                .param("publishedAt", OffsetDateTime.parse("2026-11-17T08:00:00Z"))
                .update();
        var runId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO event_extraction_runs (
                            id, article_id, content_hash, segmenter_version, extractor_version,
                            prompt_version, schema_version, model, mention_count, result
                        ) VALUES (
                            :id, :articleId, :contentHash, 'segmenter-v1', 'extractor-v11',
                            'prompt-v11', 'event-extraction-response-v8-open-mentions-v1',
                            'scripted', 1, CAST('{}' AS JSONB)
                        )
                        """)
                .param("id", runId)
                .param("articleId", articleId)
                .param("contentHash", hash("run:" + runId))
                .update();
        var mentionId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO event_mentions (
                            id, extraction_run_id, mention_index, event_type, raw_type_label, mention_key,
                            classification_state, statement, modality, arguments, event_time, evidence
                        ) VALUES (
                            :id, :runId, 0, 'ACQUISITION', 'ACQUISITION', :mentionKey,
                            'MAPPED', 'A grounded event was reported', 'OCCURRED', CAST('[]' AS JSONB),
                            CAST('{}' AS JSONB), CAST('[{"segmentId":"P001"}]' AS JSONB)
                        )
                        """)
                .param("id", mentionId)
                .param("runId", runId)
                .param("mentionKey", hash("mention:" + mentionId))
                .update();
        var eventId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO events (
                            id, canonical_type, canonical_constraints, membership_version, lifecycle_status
                        ) VALUES (:id, 'ACQUISITION', CAST('{}' AS JSONB), 0, 'OCCURRED')
                        """).param("id", eventId).update();
        return new Fixture(mentionId, eventId);
    }

    private String outboxStatus(UUID messageId) {
        return jdbc.sql("SELECT status FROM outbox_events WHERE event_id = :id")
                .param("id", messageId)
                .query(String.class)
                .single();
    }

    private long projectedVersion(UUID mentionId) {
        return jdbc.sql("""
                        SELECT assignment_version FROM candidate_mention_assignments WHERE mention_id = :id
                        """).param("id", mentionId).query(Long.class).optional().orElse(0L);
    }

    private long inboxCount(UUID messageId) {
        return jdbc.sql("SELECT count(*) FROM candidate_assignment_inbox WHERE message_id = :id")
                .param("id", messageId)
                .query(Long.class)
                .single();
    }

    private static String hash(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record Fixture(UUID mentionId, UUID eventId) {}
}
