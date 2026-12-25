package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.assignments.CurrentEventAssignmentReader;
import dev.vlfors.chainnews.events.assignments.EventAssignmentState;
import dev.vlfors.chainnews.events.internal.application.assignment.MentionAssignmentChange;
import dev.vlfors.chainnews.events.internal.application.port.EventReconciliationStore;
import dev.vlfors.chainnews.events.internal.application.port.EventResolutionWriter;
import dev.vlfors.chainnews.events.internal.application.port.MentionAssignmentLedger;
import dev.vlfors.chainnews.events.internal.application.resolution.time.NormalizedEventTime;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.EventLifecycleStatus;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.MentionResolutionFacts;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTimeKind;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.TimeGranularity;
import dev.vlfors.chainnews.events.reconciliation.EventReconciliationCommand;
import dev.vlfors.chainnews.events.reconciliation.EventReconciliationOperations;
import dev.vlfors.chainnews.events.reconciliation.EventReconciliationProgress;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class EventReconciliationPersistenceIT {
    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private MentionAssignmentLedger assignments;

    @Autowired
    private CurrentEventAssignmentReader currentAssignments;

    @Autowired
    private EventReconciliationStore operations;

    @Autowired
    private EventResolutionWriter writer;

    @Autowired
    private EventReconciliationOperations workflow;

    @Test
    void mergeSplitRestartReplayAndInverseCorrectionConvergeThroughAssignmentLifecycle() {
        var fixture = fixture(3);
        var eventA = event();
        var eventB = event();
        var eventC = event();
        var mentionA = mention(fixture.runId(), 0);
        var mentionB1 = mention(fixture.runId(), 1);
        var mentionB2 = mention(fixture.runId(), 2);
        assign(mentionA, eventA, 0);
        assign(mentionB1, eventB, 0);
        assign(mentionB2, eventB, 0);
        var correlation = UUID.randomUUID();
        var mergeId = UUID.randomUUID();
        var merge = command(
                mergeId,
                1,
                EventReconciliationCommand.Kind.MERGE,
                "CANONICAL_MERGE",
                List.of(
                        new EventReconciliationCommand.Move(1, mentionB1, eventB, eventA),
                        new EventReconciliationCommand.Move(2, mentionB2, eventB, eventA)),
                correlation);

        assertThat(workflow.submit(merge)).isEqualTo(EventReconciliationOperations.SubmitOutcome.APPLIED);
        assertThat(workflow.submit(merge)).isEqualTo(EventReconciliationOperations.SubmitOutcome.UNCHANGED);

        // Simulate a crash after the assignment transaction but before page progress is committed.
        var t0 = Instant.parse("2026-11-17T10:00:00Z");
        var firstClaim = operations.claim(mergeId, 1, t0, Duration.ofMinutes(2)).orElseThrow();
        assertThat(writer.reassign(firstClaim)).isEqualTo(1);
        var replay = operations
                .claim(mergeId, 1, t0.plus(Duration.ofMinutes(3)), Duration.ofMinutes(2))
                .orElseThrow();
        assertThat(writer.reassign(replay)).isZero();
        operations.complete(replay, t0.plus(Duration.ofMinutes(3)).plusSeconds(1));
        assertThat(workflow.processNextPage(mergeId, 1)).isEqualTo(EventReconciliationOperations.PageOutcome.COMPLETED);
        assertAssignments(Map.of(mentionA, eventA, mentionB1, eventA, mentionB2, eventA));
        assertThat(workflow.progress(mergeId).orElseThrow().status())
                .isEqualTo(EventReconciliationProgress.Status.COMPLETED);

        var splitId = UUID.randomUUID();
        var split = command(
                splitId,
                1,
                EventReconciliationCommand.Kind.SPLIT,
                "CANONICAL_SPLIT",
                List.of(
                        new EventReconciliationCommand.Move(1, mentionB1, eventA, eventB),
                        new EventReconciliationCommand.Move(2, mentionB2, eventA, eventC)),
                correlation);
        workflow.submit(split);
        assertThat(workflow.processNextPage(splitId, 1)).isEqualTo(EventReconciliationOperations.PageOutcome.APPLIED);
        assertThat(workflow.processNextPage(splitId, 1)).isEqualTo(EventReconciliationOperations.PageOutcome.COMPLETED);
        assertAssignments(Map.of(mentionA, eventA, mentionB1, eventB, mentionB2, eventC));

        var inverse = command(
                splitId,
                2,
                EventReconciliationCommand.Kind.MERGE,
                "INVERSE_CORRECTION",
                List.of(
                        new EventReconciliationCommand.Move(1, mentionB1, eventB, eventA),
                        new EventReconciliationCommand.Move(2, mentionB2, eventC, eventA)),
                correlation);
        assertThat(workflow.submit(inverse)).isEqualTo(EventReconciliationOperations.SubmitOutcome.APPLIED);
        while (workflow.processNextPage(splitId, 1) != EventReconciliationOperations.PageOutcome.COMPLETED) {}
        assertAssignments(Map.of(mentionA, eventA, mentionB1, eventA, mentionB2, eventA));

        assertThat(jdbc.sql("""
                SELECT count(*) FROM event_mention_assignment_versions
                WHERE mention_id IN (:ids) AND current
                """)
                        .param("ids", List.of(mentionA, mentionB1, mentionB2))
                        .query(Long.class)
                        .single())
                .isEqualTo(3);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM outbox_events WHERE correlation_id=:correlation
                  AND event_type='event-mention-assignment.changed'
                """)
                        .param("correlation", correlation)
                        .query(Long.class)
                        .single())
                .isEqualTo(6);
    }

    @Test
    void newerOperationVersionFencesAClaimedPageAndFailuresRemainRetryableProgress() {
        var fixture = fixture(1);
        var eventA = event();
        var eventB = event();
        var eventC = event();
        var mention = mention(fixture.runId(), 0);
        assign(mention, eventA, 0);
        var operationId = UUID.randomUUID();
        var correlation = UUID.randomUUID();
        var first = command(
                operationId,
                1,
                EventReconciliationCommand.Kind.MERGE,
                "FIRST_INTENT",
                List.of(new EventReconciliationCommand.Move(1, mention, eventA, eventB)),
                correlation);
        workflow.submit(first);
        var claimed = operations
                .claim(operationId, 1, Instant.parse("2026-11-17T11:00:00Z"), Duration.ofMinutes(2))
                .orElseThrow();
        var corrected = command(
                operationId,
                2,
                EventReconciliationCommand.Kind.MERGE,
                "CORRECTED_INTENT",
                List.of(new EventReconciliationCommand.Move(1, mention, eventA, eventC)),
                correlation);
        workflow.submit(corrected);

        assertThatThrownBy(() -> writer.reassign(claimed))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fenced");
        assertAssignments(Map.of(mention, eventA));
        assertThat(workflow.processNextPage(operationId, 10))
                .isEqualTo(EventReconciliationOperations.PageOutcome.COMPLETED);
        assertAssignments(Map.of(mention, eventC));

        var failedId = UUID.randomUUID();
        var stale = command(
                failedId,
                1,
                EventReconciliationCommand.Kind.MERGE,
                "STALE_INTENT",
                List.of(new EventReconciliationCommand.Move(1, mention, eventA, eventB)),
                correlation);
        workflow.submit(stale);
        assertThatThrownBy(() -> workflow.processNextPage(failedId, 10))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("stale reconciliation move");
        var progress = workflow.progress(failedId).orElseThrow();
        assertThat(progress.status()).isEqualTo(EventReconciliationProgress.Status.PENDING);
        assertThat(progress.attemptCount()).isEqualTo(1);
        assertThat(progress.lastErrorCode()).isEqualTo("IllegalStateException");
        assertAssignments(Map.of(mention, eventC));
    }

    private void assertAssignments(Map<UUID, UUID> expected) {
        var current = currentAssignments.findCurrent(expected.keySet());
        expected.forEach((mention, event) -> {
            assertThat(current.get(mention).state()).isEqualTo(EventAssignmentState.ASSIGNED);
            assertThat(current.get(mention).eventId()).contains(event);
            assertThat(jdbc.sql("""
                    SELECT event_id FROM event_mention_assignments WHERE mention_id=:id AND active
                    """).param("id", mention).query(UUID.class).single())
                    .isEqualTo(event);
        });
    }

    private EventReconciliationCommand command(
            UUID id,
            long version,
            EventReconciliationCommand.Kind kind,
            String reason,
            List<EventReconciliationCommand.Move> moves,
            UUID correlation) {
        return EventReconciliationCommand.capture(
                id,
                version,
                kind,
                reason,
                "event-reconciliation-v1",
                moves,
                correlation,
                UUID.randomUUID(),
                Instant.now());
    }

    private Fixture fixture(int mentionCount) {
        var articleId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO articles(id,article_key,publisher,canonical_url,title,content,content_fingerprint,
                    language,published_at,processing_state)
                VALUES (:id,:key,'Reconciliation fixture',:url,'fixture','fixture',:fingerprint,
                    'en',:publishedAt,'PROCESSING')
                """)
                .param("id", articleId)
                .param("key", hash("article:" + articleId))
                .param("url", "https://reconciliation.test/" + articleId)
                .param("fingerprint", hash("content:" + articleId))
                .param("publishedAt", OffsetDateTime.parse("2026-11-17T10:00:00Z"))
                .update();
        var runId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO event_extraction_runs(id,article_id,content_hash,segmenter_version,extractor_version,
                    prompt_version,schema_version,model,mention_count,result)
                VALUES (:id,:article,:hash,'segmenter-v1','extractor-v1','prompt-v1','schema-v1','scripted',
                    :count,'{}'::jsonb)
                """)
                .param("id", runId)
                .param("article", articleId)
                .param("hash", hash("run:" + runId))
                .param("count", mentionCount)
                .update();
        return new Fixture(runId);
    }

    private UUID mention(UUID runId, int index) {
        var id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO event_mentions(id,extraction_run_id,mention_index,event_type,raw_type_label,mention_key,
                    classification_state,statement,modality,arguments,event_time,evidence)
                VALUES (:id,:run,:index,'ACQUISITION','ACQUISITION',:key,'MAPPED',
                    'Company acquired an asset','OCCURRED','[]'::jsonb,'{}'::jsonb,
                    '[{"segmentId":"P001"}]'::jsonb)
                """)
                .param("id", id)
                .param("run", runId)
                .param("index", index)
                .param("key", hash(runId + ":" + index))
                .update();
        return id;
    }

    private UUID event() {
        var id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO events(id,canonical_type,canonical_constraints,membership_version,lifecycle_status)
                VALUES (:id,'ACQUISITION','{}'::jsonb,0,'OCCURRED')
                """).param("id", id).update();
        return id;
    }

    private void assign(UUID mentionId, UUID eventId, long version) {
        var assignmentId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO event_mention_assignments(id,mention_id,event_id,assignment_version,
                    resolution_policy_version,active)
                VALUES (:id,:mention,:event,:version,'fixture-policy-v1',TRUE)
                """)
                .param("id", assignmentId)
                .param("mention", mentionId)
                .param("event", eventId)
                .param("version", version)
                .update();
        jdbc.sql("""
                INSERT INTO event_resolution_decisions(id,mention_id,processing_version,outcome,reason,
                    resolution_policy_version,selected_candidate_event_id,resolved_event_id,assignment_id,
                    expected_membership_version,resulting_membership_version,source_facts,verification_results,
                    active_concurrent_backlog)
                VALUES (:id,:mention,:processing,'ATTACH_EXISTING','FIXTURE','fixture-policy-v1',:event,:event,
                    :assignment,0,1,CAST(:facts AS JSONB),'[]'::jsonb,FALSE)
                """)
                .param("id", UUID.randomUUID())
                .param("mention", mentionId)
                .param("processing", "fixture-" + mentionId)
                .param("event", eventId)
                .param("assignment", assignmentId)
                .param("facts", json.writeValueAsString(facts()))
                .update();
        assignments.record(new MentionAssignmentChange(
                mentionId,
                EventAssignmentState.ASSIGNED,
                Optional.of(eventId),
                "FIXTURE",
                "fixture-policy-v1",
                UUID.randomUUID(),
                UUID.randomUUID()));
    }

    private static MentionResolutionFacts facts() {
        return new MentionResolutionFacts(
                EventType.ACQUISITION,
                new NormalizedEventTime(
                        EventTimeKind.UNKNOWN,
                        TimeGranularity.UNKNOWN,
                        Optional.empty(),
                        "event-time-normalization-v1"),
                new ConfirmedIdentityFacts("entity-resolution-v8", Map.of(), Set.of()),
                EventLifecycleStatus.OCCURRED);
    }

    private static String hash(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private record Fixture(UUID runId) {}
}
