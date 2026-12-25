package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.internal.application.analysis.EventVersionKey;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisContextProvider;
import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFacts;
import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFactsBootstrapReader;
import dev.vlfors.chainnews.events.causalcontext.EventPairRequest;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshot;
import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbeddingIdentity;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTimeKind;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.TimeGranularity;
import dev.vlfors.chainnews.events.internal.application.port.EntityRelationReader;
import dev.vlfors.chainnews.events.internal.application.port.EventResolutionWriter;
import dev.vlfors.chainnews.events.internal.application.port.CanonicalEntityRegistry;
import dev.vlfors.chainnews.events.internal.application.entity.CanonicalEntityType;
import dev.vlfors.chainnews.events.internal.application.port.ExtractionResultStore;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.EventResolutionDecision;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.EventLifecycleStatus;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.EventResolutionOutcome;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionPolicy;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateEvent;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateRetrievalPolicy;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateRetrievalSnapshot;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.RetrievedMentionCandidate;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.SupportingMention;
import dev.vlfors.chainnews.events.internal.application.resolution.time.CanonicalTimeInterval;
import dev.vlfors.chainnews.events.internal.application.resolution.time.NormalizedEventTime;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEvaluationStatus;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEventEvaluation;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.MentionResolutionFacts;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionCheck;
import dev.vlfors.chainnews.events.internal.application.resolution.write.CanonicalEventDraft;
import dev.vlfors.chainnews.events.internal.application.resolution.write.EventResolutionWriteCommand;
import dev.vlfors.chainnews.events.internal.application.resolution.write.StaleEventMembershipException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.context.ApplicationContext;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.DefaultApplicationArguments;
import dev.vlfors.chainnews.events.causalcontext.CausalAnalysisContextReader;
import dev.vlfors.chainnews.events.causalcontext.EventContextRequest;
import dev.vlfors.chainnews.events.causalcontext.EventContextResult;

import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.nio.charset.StandardCharsets;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotExport;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotReader;
import dev.vlfors.chainnews.events.internal.adapter.persistence.JdbcEventGraphSnapshotHistory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static dev.vlfors.chainnews.events.internal.application.resolution.decision.EventResolutionOutcome.ATTACH_EXISTING;
import static dev.vlfors.chainnews.events.internal.application.resolution.decision.EventResolutionOutcome.CREATE_NEW;
import static dev.vlfors.chainnews.events.internal.application.resolution.decision.EventResolutionOutcome.DEFER_AMBIGUOUS;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LIFECYCLE_COMPATIBLE;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_UNKNOWN;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TYPE_CONFLICT;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LOCATION_NOT_REQUIRED;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_MATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_OVERLAP;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TYPE_MATCH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class EventResolutionWriterPersistenceIT {

    private static final UUID BUYER_ID = new UUID(0, 101);
    private static final UUID TARGET_ID = new UUID(0, 102);

    private final JdbcClient jdbcClient;
    private final EventResolutionWriter writer;
    private final CanonicalEntityRegistry entityRegistry;
    private final CanonicalEventFactsBootstrapReader bootstrapReader;
    private final TransactionTemplate transactions;
    private final CausalAnalysisContextReader contextReader;
    private final ApplicationContext applicationContext;
    private final ResolutionDecisionPolicy decisionPolicy = new ResolutionDecisionPolicy();

    @Autowired
    private EventGraphSnapshotExport graphExport;

    @Autowired
    private EventGraphSnapshotReader graphSnapshotReader;

    @Autowired
    private JdbcEventGraphSnapshotHistory graphSnapshotHistory;

    @Autowired
    private ExtractionResultStore extractionResults;

    @Autowired
    EventResolutionWriterPersistenceIT(
            JdbcClient jdbcClient,
            EventResolutionWriter writer,
            CanonicalEntityRegistry entityRegistry,
            CanonicalEventFactsBootstrapReader bootstrapReader,
            TransactionTemplate transactions,
            CausalAnalysisContextReader contextReader,
            ApplicationContext applicationContext) {
        this.jdbcClient = jdbcClient;
        this.writer = writer;
        this.entityRegistry = entityRegistry;
        this.bootstrapReader = bootstrapReader;
        this.transactions = transactions;
        this.contextReader = contextReader;
        this.applicationContext = applicationContext;
    }

    @Test
    void createsEventAssignmentAndDecisionIdempotently() {
        var mentionId = saveMention(EventType.ACQUISITION);
        var facts = acquisitionFacts();
        var snapshot = emptySnapshot(mentionId);
        var decision = decisionPolicy.decide(facts, List.of(), false);
        var eventId = UUID.randomUUID();
        var correlationId = UUID.randomUUID();
        var causationId = UUID.randomUUID();
        var command = new EventResolutionWriteCommand(
                UUID.randomUUID(),
                mentionId,
                "resolution-run-v1",
                facts,
                Optional.of(snapshot),
                List.of(),
                false,
                decision,
                Optional.of(new CanonicalEventDraft(
                        eventId,
                        facts.eventType(),
                        facts.time(),
                        facts.identities(),
                        EventLifecycleStatus.OCCURRED,
                        "canonical-event-constraints-v1")),
                correlationId,
                causationId);

        var first = writer.write(command);
        var replay = writer.write(command);

        assertThat(decision.outcome()).isEqualTo(CREATE_NEW);
        assertThat(first.replayed()).isFalse();
        assertThat(first.resolvedEventId()).contains(eventId);
        assertThat(first.resultingMembershipVersion()).contains(1L);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.decisionId()).isEqualTo(first.decisionId());
        assertThat(replay.assignmentId()).isEqualTo(first.assignmentId());
        assertThat(count("events", "id", eventId)).isEqualTo(1);
        assertThat(count("event_mention_assignments", "mention_id", mentionId)).isEqualTo(1);
        assertThat(count("event_resolution_decisions", "mention_id", mentionId)).isEqualTo(1);
        assertThat(jdbcClient
                        .sql("""
                        SELECT concat_ws('|',
                            aggregate_id,
                            aggregate_version,
                            correlation_id,
                            causation_id,
                            schema_version,
                            payload ->> 'eventId',
                            payload ->> 'membershipVersion')
                        FROM outbox_events
                        WHERE aggregate_type = 'CANONICAL_EVENT'
                          AND aggregate_id = :eventId
                          AND event_type = 'canonical-event.changed'
                        """)
                        .param("eventId", eventId)
                        .query(String.class)
                        .single())
                .isEqualTo(String.join(
                        "|",
                        eventId.toString(),
                        "1",
                        correlationId.toString(),
                        causationId.toString(),
                        "1",
                        eventId.toString(),
                        "1"));
        assertThat(jdbcClient
                        .sql("""
                        SELECT concat_ws('|', schema_version,
                            payload #>> '{facts,eventId}',
                            payload #>> '{facts,eventFactsVersion}',
                            payload #>> '{facts,snapshotVersion}')
                        FROM outbox_events
                        WHERE aggregate_type = 'CANONICAL_EVENT'
                          AND aggregate_id = :eventId
                          AND event_type = 'canonical-event.changed.v2'
                        """)
                        .param("eventId", eventId)
                        .query(String.class)
                        .single())
                .isEqualTo("2|" + eventId + "|1|1");
    }

    @Test
    void createsProvisionalEventDuringEntityCatalogColdStart() {
        var mentionId = saveMention(EventType.ACQUISITION);
        var facts = provisionalAcquisitionFacts();
        var decision = decisionPolicy.decide(facts, List.of(), false);
        var eventId = UUID.randomUUID();
        var command = new EventResolutionWriteCommand(
                UUID.randomUUID(),
                mentionId,
                "cold-start-resolution-v1",
                facts,
                Optional.of(emptySnapshot(mentionId)),
                List.of(),
                false,
                decision,
                Optional.of(new CanonicalEventDraft(
                        eventId,
                        facts.eventType(),
                        facts.time(),
                        facts.identities(),
                        EventLifecycleStatus.OCCURRED,
                        "canonical-event-constraints-v1")));

        var result = writer.write(command);

        assertThat(result.outcome()).isEqualTo(CREATE_NEW);
        assertThat(result.resolvedEventId()).contains(eventId);
        assertThat(jdbcClient
                        .sql("""
                        SELECT identity_status
                        FROM events
                        WHERE id = :eventId
                        """)
                        .param("eventId", eventId)
                        .query(String.class)
                        .single())
                .isEqualTo("PROVISIONAL");
        assertThat(count("event_mention_assignments", "mention_id", mentionId)).isEqualTo(1);
    }

    @Test
    void firstSeenIncompleteMentionIsAssignedToAProvisionalEvent() {
        var mentionId = saveMention(EventType.ACQUISITION);
        var facts = missingTargetFacts();
        var decision = decisionPolicy.decideIncompleteIdentityAfterRetrieval(facts, List.of(), false);
        var eventId = UUID.randomUUID();
        var command = new EventResolutionWriteCommand(
                UUID.randomUUID(),
                mentionId,
                "first-seen-incomplete-v1",
                facts,
                Optional.of(emptySnapshot(mentionId)),
                List.of(),
                false,
                decision,
                Optional.of(new CanonicalEventDraft(
                        eventId,
                        facts.eventType(),
                        facts.time(),
                        facts.identities(),
                        EventLifecycleStatus.OCCURRED,
                        "canonical-event-constraints-v1")));

        var result = writer.write(command);

        assertThat(decision.reason()).isEqualTo(ResolutionDecisionReason.FIRST_SEEN_INCOMPLETE);
        assertThat(result.outcome()).isEqualTo(CREATE_NEW);
        assertThat(result.resolvedEventId()).contains(eventId);
        assertThat(jdbcClient
                        .sql("SELECT identity_status FROM events WHERE id = :eventId")
                        .param("eventId", eventId)
                        .query(String.class)
                        .single())
                .isEqualTo("PROVISIONAL");
        assertThat(count("event_mentions", "id", mentionId)).isEqualTo(1);
        assertThat(count("event_mention_assignments", "mention_id", mentionId)).isEqualTo(1);
    }

    @Test
    void unknownCandidateDoesNotEraseACompleteMention() {
        var mentionId = saveMention(EventType.ACQUISITION);
        var facts = acquisitionFacts();
        var supportingMentionId = saveMention(EventType.ACQUISITION);
        var unknownEventId = saveEvent(1);
        var supportingAssignmentId = saveAssignment(supportingMentionId, unknownEventId, 0);
        var hit = new RetrievedMentionCandidate(supportingMentionId, 0.95, 1);
        var snapshot = new CandidateRetrievalSnapshot(
                identity(mentionId),
                EventType.ACQUISITION,
                retrievalPolicy(),
                List.of(hit),
                List.of(new CandidateEvent(
                        unknownEventId,
                        List.of(new SupportingMention(supportingMentionId, 0.95, 1, supportingAssignmentId, 0)),
                        0.95,
                        1,
                        1)),
                List.of());
        var unknown = new CandidateEventEvaluation(
                unknownEventId,
                1,
                ResolutionCheck.pass(TYPE_MATCH),
                ResolutionCheck.unknown(TIME_UNKNOWN),
                ResolutionCheck.pass(PARTICIPANT_MATCH),
                ResolutionCheck.pass(LOCATION_NOT_REQUIRED),
                ResolutionCheck.pass(LIFECYCLE_COMPATIBLE),
                CandidateEvaluationStatus.UNKNOWN);
        var decision = decisionPolicy.decide(facts, List.of(unknown), false);
        var provisionalEventId = UUID.randomUUID();
        var command = new EventResolutionWriteCommand(
                UUID.randomUUID(),
                mentionId,
                "unknown-candidate-retention-v1",
                facts,
                Optional.of(snapshot),
                List.of(unknown),
                false,
                decision,
                Optional.of(new CanonicalEventDraft(
                        provisionalEventId,
                        facts.eventType(),
                        facts.time(),
                        facts.identities(),
                        EventLifecycleStatus.OCCURRED,
                        "canonical-event-constraints-v1")));

        var result = writer.write(command);

        assertThat(decision.reason()).isEqualTo(ResolutionDecisionReason.NO_ADMISSIBLE_CANDIDATE_PROVISIONAL);
        assertThat(result.outcome()).isEqualTo(CREATE_NEW);
        assertThat(result.resolvedEventId()).contains(provisionalEventId);
        assertThat(jdbcClient
                        .sql("SELECT identity_status FROM events WHERE id = :eventId")
                        .param("eventId", provisionalEventId)
                        .query(String.class)
                        .single())
                .isEqualTo("PROVISIONAL");
        assertThat(count("event_mention_assignments", "mention_id", mentionId)).isEqualTo(1);
    }

    @Test
    void canonicalEntityPromotionCreatesSnapshotAndCandidateFactsV2() {
        var entityId = UUID.randomUUID();
        var eventId = writeEventWithProvisionalEntity(entityId);

        entityRegistry.register(entityId, CanonicalEntityType.ORGANIZATION, "Acme", "acme-" + entityId, Map.of());

        assertThat(jdbcClient
                        .sql("SELECT identity_status FROM events WHERE id = :eventId")
                        .param("eventId", eventId)
                        .query(String.class)
                        .single())
                .isEqualTo("CONFIRMED");
        assertThat(count("event_constraint_snapshots", "event_id", eventId)).isEqualTo(2);
        assertThat(jdbcClient
                        .sql("""
                SELECT concat_ws('|', count(*), max((payload #>> '{facts,eventFactsVersion}')::bigint),
                    bool_and((payload #>> '{facts,membershipVersion}')::bigint = 1))
                FROM outbox_events WHERE aggregate_id = :eventId
                  AND event_type = 'canonical-event.changed.v2'
                """)
                        .param("eventId", eventId)
                        .query(String.class)
                        .single())
                .isEqualTo("2|2|t");
    }

    @Test
    void bootstrapExportBeforeFirstChangeSharesTheV2FactsVersionSequence() {
        var entityId = UUID.randomUUID();
        var eventId = writeEventWithProvisionalEntity(entityId);
        // An Event created before candidate facts state existed has no version row yet.
        jdbcClient
                .sql("DELETE FROM event_candidate_facts_state WHERE event_id = :eventId")
                .param("eventId", eventId)
                .update();

        assertThat(bootstrapFactsVersion(eventId)).isEqualTo(1);

        entityRegistry.register(entityId, CanonicalEntityType.ORGANIZATION, "Acme", "acme-" + entityId, Map.of());

        assertThat(jdbcClient
                        .sql("""
                SELECT max((payload #>> '{facts,eventFactsVersion}')::bigint)
                FROM outbox_events WHERE aggregate_id = :eventId
                  AND event_type = 'canonical-event.changed.v2'
                """)
                        .param("eventId", eventId)
                        .query(Long.class)
                        .single())
                .isEqualTo(2);
        assertThat(bootstrapFactsVersion(eventId)).isEqualTo(2);
    }

    @Test
    void bootstrapDuringUncommittedChangeExportsTheCommittedFactsUnderTheirVersion() throws Exception {
        var entityId = UUID.randomUUID();
        var eventId = writeEventWithProvisionalEntity(entityId);
        assertThat(bootstrapFactsVersion(eventId)).isEqualTo(1);
        var changed = new CountDownLatch(1);
        var commit = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var writerRun = executor.submit(() -> transactions.executeWithoutResult(status -> {
                entityRegistry.register(
                        entityId, CanonicalEntityType.ORGANIZATION, "Acme", "acme-" + entityId, Map.of());
                changed.countDown();
                try {
                    commit.await();
                } catch (InterruptedException interrupted) {
                    throw new IllegalStateException(interrupted);
                }
            }));
            changed.await();
            var bootstrap = executor.submit(() -> bootstrapFacts(eventId));
            Thread.sleep(300);
            assertThat(bootstrap).isNotDone();
            commit.countDown();
            writerRun.get(10, TimeUnit.SECONDS);

            var exported = bootstrap.get(10, TimeUnit.SECONDS);
            assertThat(exported.eventFactsVersion()).isEqualTo(2);
            assertThat(exported.entities())
                    .allSatisfy(entity -> assertThat(entity.provisional()).isFalse());
        } finally {
            commit.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void causalContextReturnsExactHistoryAndMarksOlderFactsStale() {
        var entityId = UUID.randomUUID();
        var eventId = writeEventWithProvisionalEntity(entityId);

        var first = readContext(eventId, 1, 1);
        assertThat(first.status()).isEqualTo(EventContextResult.Status.FOUND);
        assertThat(first.facts().entities())
                .allSatisfy(entity -> assertThat(entity.provisional()).isTrue());
        assertThat(first.evidence().baseline()).isFalse();
        assertThat(first.evidence().items()).singleElement().satisfies(item -> {
            assertThat(item.publisher()).isEqualTo("Resolution test");
            assertThat(item.contentHash()).matches("[0-9a-f]{64}");
            assertThat(item.startOffset()).isNotNull();
            assertThat(item.endOffset()).isGreaterThan(item.startOffset());
            assertThat(item.quoteHash()).matches("[0-9a-f]{64}");
        });

        entityRegistry.register(entityId, CanonicalEntityType.ORGANIZATION, "Acme", "acme-" + entityId, Map.of());

        var stale = readContext(eventId, 1, 1);
        assertThat(stale.status()).isEqualTo(EventContextResult.Status.STALE);
        assertThat(stale.currentEventFactsVersion()).isEqualTo(2);
        var current = readContext(eventId, 2, 1);
        assertThat(current.status()).isEqualTo(EventContextResult.Status.FOUND);
        assertThat(current.facts().entities())
                .allSatisfy(entity -> assertThat(entity.provisional()).isFalse());
        assertThat(jdbcClient
                        .sql("SELECT COUNT(*) FROM event_candidate_facts_history WHERE event_id = :eventId")
                        .param("eventId", eventId)
                        .query(Long.class)
                        .single())
                .isEqualTo(2);
    }

    @Test
    void preHistoryMembershipUsesTheEarliestRecordedEvidenceAsBaseline() {
        var eventId = writeEventWithProvisionalEntity(UUID.randomUUID());
        // Simulate membership changes that happened before evidence history existed.
        jdbcClient
                .sql("DELETE FROM event_evidence_history WHERE event_id = :eventId")
                .param("eventId", eventId)
                .update();
        jdbcClient
                .sql("UPDATE events SET membership_version = 3 WHERE id = :eventId")
                .param("eventId", eventId)
                .update();
        bootstrapFacts(eventId);

        var baseline = readContext(eventId, 1, 1);
        assertThat(baseline.status()).isEqualTo(EventContextResult.Status.FOUND);
        assertThat(baseline.evidence().baseline()).isTrue();
        assertThat(baseline.evidence().requestedMembershipVersion()).isEqualTo(1);
        assertThat(baseline.evidence().membershipVersion()).isEqualTo(3);
        assertThat(readContext(eventId, 1, 3).evidence().baseline()).isFalse();
        assertThat(readContext(eventId, 1, 4).status()).isEqualTo(EventContextResult.Status.HISTORY_MISSING);
    }

    @Test
    void historyBackfillPublishesV2WhenFactsDriftedFromTheLastFingerprint() throws Exception {
        var eventId = writeEventWithProvisionalEntity(UUID.randomUUID());
        jdbcClient
                .sql("DELETE FROM event_candidate_facts_history WHERE event_id = :eventId")
                .param("eventId", eventId)
                .update();
        jdbcClient
                .sql("UPDATE event_candidate_facts_state SET facts_fingerprint = :drifted WHERE event_id = :eventId")
                .param("drifted", "a".repeat(64))
                .param("eventId", eventId)
                .update();
        jdbcClient.sql("DELETE FROM event_history_backfill_state").update();

        var backfill = applicationContext.getBeansOfType(ApplicationRunner.class).values().stream()
                .filter(runner -> runner.getClass().getSimpleName().startsWith("EventHistoryBackfill"))
                .findFirst()
                .orElseThrow();
        backfill.run(new DefaultApplicationArguments());

        assertThat(contextReader.historyReady()).isTrue();
        assertThat(readContext(eventId, 2, 1).status()).isEqualTo(EventContextResult.Status.FOUND);
        assertThat(jdbcClient
                        .sql("""
                SELECT max((payload #>> '{facts,eventFactsVersion}')::bigint)
                FROM outbox_events WHERE aggregate_id = :eventId
                  AND event_type = 'canonical-event.changed.v2'
                """)
                        .param("eventId", eventId)
                        .query(Long.class)
                        .single())
                .isEqualTo(2);

        backfill.run(new DefaultApplicationArguments());
        assertThat(readContext(eventId, 2, 1).currentEventFactsVersion()).isEqualTo(2);
    }

    /** REL-46: no stated time → the week before the first article for search, still unknown for causality. */
    @Test
    void occurredEventWithoutTimeGetsPublicationFallbackForSearchButNotForCausality() {
        var entityId = UUID.randomUUID();
        jdbcClient
                .sql("""
                INSERT INTO entities (
                    id, entity_type, canonical_name, normalized_name, status, normalization_version
                ) VALUES (:id, 'ORGANIZATION', 'Acme', :normalizedName, 'PROVISIONAL', 'entity-name-normalization-v1')
                """)
                .param("id", entityId)
                .param("normalizedName", "acme-" + entityId)
                .update();
        var mentionId = saveMention(EventType.ACQUISITION);
        var facts = new MentionResolutionFacts(
                EventType.ACQUISITION,
                new NormalizedEventTime(
                        EventTimeKind.UNKNOWN,
                        TimeGranularity.UNKNOWN,
                        Optional.empty(),
                        "event-time-normalization-v2"),
                new ConfirmedIdentityFacts(
                        "identity-resolution-v1",
                        Map.of(
                                EventArgumentRole.BUYER, Set.of(entityId),
                                EventArgumentRole.TARGET, Set.of(entityId)),
                        Set.of(),
                        Set.of(entityId)),
                EventLifecycleStatus.OCCURRED);
        var decision = decisionPolicy.decide(facts, List.of(), false);
        var eventId = UUID.fromString("fffffffe" + UUID.randomUUID().toString().substring(8));
        writer.write(new EventResolutionWriteCommand(
                UUID.randomUUID(),
                mentionId,
                "time-fallback-resolution-v1",
                facts,
                Optional.of(emptySnapshot(mentionId)),
                List.of(),
                false,
                decision,
                Optional.of(new CanonicalEventDraft(
                        eventId,
                        facts.eventType(),
                        facts.time(),
                        facts.identities(),
                        facts.lifecycle(),
                        "canonical-event-constraints-v1"))));
        var published = jdbcClient
                .sql("""
                SELECT article.published_at FROM event_mentions mention
                JOIN event_extraction_runs run ON run.id = mention.extraction_run_id
                JOIN articles article ON article.id = run.article_id WHERE mention.id = :id
                """)
                .param("id", mentionId)
                .query(OffsetDateTime.class)
                .single()
                .toInstant();

        var search = bootstrapFacts(eventId);
        assertThat(search.timeBasis()).isEqualTo(CanonicalEventFacts.TimeBasis.PUBLICATION_FALLBACK);
        assertThat(search.timeEndExclusive()).isEqualTo(published);
        assertThat(search.timeStart()).isEqualTo(published.minus(Duration.ofDays(7)));
        assertThat(search.timeGranularity().name()).isEqualTo("DAY");

        var causal = readContext(eventId, search.eventFactsVersion(), 1);
        assertThat(causal.status()).isEqualTo(EventContextResult.Status.FOUND);
        assertThat(causal.facts().timeStart()).isNull();
        assertThat(causal.facts().timeEndExclusive()).isNull();
        assertThat(causal.facts().timeGranularity()).isEqualTo("UNKNOWN");
    }

    /** REL-65: asset family over catalog relations — one hop, two hops through a shared entity, not subsidiaries. */
    @Test
    void entityRelationReaderFindsAssetFamiliesButNotSubsidiaries() {
        var crude = UUID.randomUUID();
        var brent = UUID.randomUUID();
        var wti = UUID.randomUUID();
        var parent = UUID.randomUUID();
        var child = UUID.randomUUID();
        for (var id : List.of(crude, brent, wti, parent, child)) {
            jdbcClient.sql("""
                    INSERT INTO entities (id, entity_type, canonical_name, normalized_name, status, normalization_version)
                    VALUES (:id, 'ASSET', :name, :name, 'CANONICAL', 'entity-name-normalization-v1')
                    """).param("id", id).param("name", "rel65-" + id).update();
        }
        relate(crude, brent, "UNDERLYING_ASSET_OF");
        relate(crude, wti, "UNDERLYING_ASSET_OF");
        relate(parent, child, "SUBSIDIARY_OF");
        var reader = applicationContext.getBean(EntityRelationReader.class);

        assertThat(reader.related(List.of(crude), List.of(brent))).isTrue();
        assertThat(reader.related(List.of(brent), List.of(wti)))
                .as("two hops through crude oil")
                .isTrue();
        assertThat(reader.related(List.of(parent), List.of(child))).isFalse();
        assertThat(reader.related(List.of(brent), List.of(child))).isFalse();
    }

    private void relate(UUID from, UUID to, String type) {
        jdbcClient
                .sql("""
                INSERT INTO entity_relations (id, from_entity_id, to_entity_id, relation_type, source)
                VALUES (:id, :from, :to, :type, 'CATALOG')
                """)
                .param("id", UUID.randomUUID())
                .param("from", from)
                .param("to", to)
                .param("type", type)
                .update();
    }

    @Test
    void causalityContextAdapterMapsExactHistoryToItsDomain() {
        var eventId = writeEventWithProvisionalEntity(UUID.randomUUID());
        var provider = applicationContext.getBean(CausalAnalysisContextProvider.class);
        var key = new EventVersionKey(eventId, 1, 1);

        var context = provider.load(List.of(key)).get(key);

        assertThat(context.status().name()).isEqualTo("FOUND");
        assertThat(context.facts().time().lifecycle().name()).isEqualTo("OCCURRED");
        // Provisional entities are not confirmed facts and never reach the prompt.
        assertThat(context.facts().entities()).isEmpty();
        assertThat(context.evidence().items())
                .singleElement()
                .satisfies(item -> assertThat(item.eventId()).isEqualTo(eventId));
    }

    private EventContextResult readContext(UUID eventId, long factsVersion, long membershipVersion) {
        return contextReader
                .read(List.of(new EventContextRequest(eventId, factsVersion, membershipVersion)))
                .getFirst();
    }

    private UUID writeEventWithProvisionalEntity(UUID entityId) {
        jdbcClient
                .sql("""
                INSERT INTO entities (
                    id, entity_type, canonical_name, normalized_name, status, normalization_version
                ) VALUES (:id, 'ORGANIZATION', 'Acme', :normalizedName, 'PROVISIONAL', 'entity-name-normalization-v1')
                """)
                .param("id", entityId)
                .param("normalizedName", "acme-" + entityId)
                .update();
        var mentionId = saveMention(EventType.ACQUISITION);
        var facts = new MentionResolutionFacts(
                EventType.ACQUISITION,
                acquisitionFacts().time(),
                new ConfirmedIdentityFacts(
                        "identity-resolution-v1",
                        Map.of(
                                EventArgumentRole.BUYER, Set.of(entityId),
                                EventArgumentRole.TARGET, Set.of(entityId)),
                        Set.of(),
                        Set.of(entityId)),
                EventLifecycleStatus.OCCURRED);
        var decision = decisionPolicy.decide(facts, List.of(), false);
        var eventId = UUID.fromString("fffffffe" + UUID.randomUUID().toString().substring(8));
        writer.write(new EventResolutionWriteCommand(
                UUID.randomUUID(),
                mentionId,
                "promotion-resolution-v1",
                facts,
                Optional.of(emptySnapshot(mentionId)),
                List.of(),
                false,
                decision,
                Optional.of(new CanonicalEventDraft(
                        eventId,
                        facts.eventType(),
                        facts.time(),
                        facts.identities(),
                        facts.lifecycle(),
                        "canonical-event-constraints-v1"))));
        return eventId;
    }

    private long bootstrapFactsVersion(UUID eventId) {
        return bootstrapFacts(eventId).eventFactsVersion();
    }

    private CanonicalEventFacts bootstrapFacts(UUID eventId) {
        // Start right before this Event so fixtures written directly into events are not exported.
        var lsb = eventId.getLeastSignificantBits();
        var before = new UUID(eventId.getMostSignificantBits() - (lsb == 0 ? 1 : 0), lsb - 1);
        var page = bootstrapReader.readAfter(before.toString(), 1);
        assertThat(page.items()).extracting(it -> it.eventId()).containsExactly(eventId);
        return page.items().getFirst();
    }

    @Test
    void concurrentDuplicateCreateProducesOneAtomicResult() throws Exception {
        var mentionId = saveMention(EventType.ACQUISITION);
        var facts = acquisitionFacts();
        var snapshot = emptySnapshot(mentionId);
        var decision = decisionPolicy.decide(facts, List.of(), false);
        var eventId = UUID.randomUUID();
        var command = new EventResolutionWriteCommand(
                UUID.randomUUID(),
                mentionId,
                "concurrent-resolution-run-v1",
                facts,
                Optional.of(snapshot),
                List.of(),
                false,
                decision,
                Optional.of(new CanonicalEventDraft(
                        eventId,
                        facts.eventType(),
                        facts.time(),
                        facts.identities(),
                        EventLifecycleStatus.OCCURRED,
                        "canonical-event-constraints-v1")));
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);

        try {
            var first = executor.submit(() -> {
                ready.countDown();
                start.await();
                return writer.write(command);
            });
            var second = executor.submit(() -> {
                ready.countDown();
                start.await();
                return writer.write(command);
            });
            ready.await();
            start.countDown();

            var results = List.of(first.get(), second.get());

            assertThat(results).extracting(result -> result.replayed()).containsExactlyInAnyOrder(false, true);
            assertThat(results).extracting(result -> result.decisionId()).containsOnly(command.requestedDecisionId());
            assertThat(count("events", "id", eventId)).isEqualTo(1);
            assertThat(count("event_mention_assignments", "mention_id", mentionId))
                    .isEqualTo(1);
            assertThat(count("event_resolution_decisions", "mention_id", mentionId))
                    .isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void reprocessingSupersedesThePreviousAssignmentAndRefreshesBothEvents() {
        var sourceMentionId = saveMention(EventType.ACQUISITION);
        var supportingMentionId = saveMention(EventType.ACQUISITION);
        var previousEventId = saveEvent(1);
        var targetEventId = saveEvent(3);
        saveAssignment(sourceMentionId, previousEventId, 0);
        var supportingAssignmentId = saveAssignment(supportingMentionId, targetEventId, 0);
        var facts = acquisitionFacts();
        var snapshot =
                candidateEvidence(sourceMentionId, supportingMentionId, supportingAssignmentId, targetEventId, 3);
        var evaluation = admissible(targetEventId, 3);
        var decision = decisionPolicy.decide(facts, List.of(evaluation), false);
        var command = new EventResolutionWriteCommand(
                UUID.randomUUID(),
                sourceMentionId,
                "resolution-reprocessing-v2",
                facts,
                Optional.of(snapshot),
                List.of(evaluation),
                false,
                decision,
                Optional.empty());

        var result = writer.write(command);

        assertThat(result.resolvedEventId()).contains(targetEventId);
        assertThat(eventMembershipVersion(previousEventId)).isEqualTo(2);
        assertThat(eventMembershipVersion(targetEventId)).isEqualTo(4);
        assertThat(jdbcClient
                        .sql("""
                        SELECT event_id, assignment_version
                        FROM event_mention_assignments
                        WHERE mention_id = :mentionId AND active
                        """)
                        .param("mentionId", sourceMentionId)
                        .query((row, rowNumber) ->
                                Map.entry(row.getObject("event_id", UUID.class), row.getLong("assignment_version")))
                        .single())
                .isEqualTo(Map.entry(targetEventId, 1L));
        assertThat(jdbcClient
                        .sql("""
                        SELECT CAST(canonical_constraints->>'sourceMentionCount'
                                    AS INTEGER)
                        FROM events
                        WHERE id = :eventId
                        """)
                        .param("eventId", previousEventId)
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    @Test
    void relationClaimLinkFollowsReassignmentAndBecomesSelfPairWhenBothSidesJoinOneEvent() {
        var causeMentionId = saveMention(EventType.ACQUISITION);
        var effectMentionId = saveMention(EventType.ACQUISITION);
        var causeEventId = saveEvent(1);
        var targetEventId = createEvent();
        var supportingMentionId = activeMentionOf(targetEventId);
        saveAssignment(causeMentionId, causeEventId, 0);
        saveAssignment(effectMentionId, saveEvent(1), 0);
        var claimId = saveRelationClaim(causeMentionId, effectMentionId, false);
        saveRelationClaim(effectMentionId, causeMentionId, true);

        attachToEvent(effectMentionId, supportingMentionId, targetEventId, 1);

        assertThat(link(causeEventId, targetEventId))
                .isEqualTo(new LinkRow("ACTIVE", List.of(claimId), "EXPLICIT", 1, 1));
        assertThat(linkMessages(causeEventId, targetEventId)).containsExactly("ACTIVE:1");
        assertThat(count("event_relation_claim_links", "cause_event_id", targetEventId))
                .as("the negated reverse claim forms no link")
                .isZero();
        var pair = new EventPairRequest(targetEventId, causeEventId);
        assertThat(contextReader.findRelationClaims(List.of(pair, pair)))
                .singleElement()
                .satisfies(set -> assertThat(set.claims()).singleElement().satisfies(claim -> {
                    assertThat(claim.claimId()).isEqualTo(claimId);
                    assertThat(claim.causeEventId()).isEqualTo(causeEventId);
                    assertThat(claim.effectEventId()).isEqualTo(targetEventId);
                    assertThat(claim.publisherKey()).isEqualTo("resolution test");
                    assertThat(claim.kind()).isEqualTo("EXPLICIT");
                    assertThat(claim.quote()).isEqualTo("triggered");
                }));

        attachToEvent(causeMentionId, supportingMentionId, targetEventId, 2);

        assertThat(link(causeEventId, targetEventId)).isEqualTo(new LinkRow("REMOVED", List.of(), null, 0, 2));
        assertThat(link(targetEventId, targetEventId))
                .isEqualTo(new LinkRow("SELF_PAIR", List.of(claimId), "EXPLICIT", 1, 1));
        assertThat(linkMessages(causeEventId, targetEventId)).containsExactly("ACTIVE:1", "REMOVED:2");
        assertThat(linkMessages(targetEventId, targetEventId)).isEmpty();
        assertThat(contextReader.findRelationClaims(List.of(pair)))
                .singleElement()
                .satisfies(set -> assertThat(set.claims())
                        .as("a removed link exposes no claims")
                        .isEmpty());
    }

    @Test
    void claimWhoseCauseIsTheReportingSourcesStatementDefersItsLinkWithoutPublishing() {
        var causeMentionId = saveMention(EventType.PUBLIC_STATEMENT);
        var effectMentionId = saveMention(EventType.ACQUISITION);
        var causeEventId = saveEvent(1);
        var targetEventId = createEvent();
        jdbcClient.sql("""
                        UPDATE event_mentions
                        SET arguments = CAST('[{"role":"ORGANIZATION","value":"Wells Fargo"}]' AS JSONB)
                        WHERE id = :id
                        """).param("id", causeMentionId).update();
        saveAssignment(causeMentionId, causeEventId, 0);
        saveAssignment(effectMentionId, saveEvent(1), 0);
        var claimId = saveRelationClaim(causeMentionId, effectMentionId, false);
        jdbcClient.sql("""
                        UPDATE event_relation_claims SET attribution = 'ATTRIBUTED', attributed_to = 'Wells Fargo'
                        WHERE id = :id
                        """).param("id", claimId).update();

        attachToEvent(effectMentionId, activeMentionOf(targetEventId), targetEventId, 1);

        assertThat(link(causeEventId, targetEventId))
                .isEqualTo(new LinkRow("DEFERRED", List.of(claimId), "EXPLICIT", 1, 1));
        assertThat(jdbcClient
                        .sql("""
                        SELECT deferred_claims::text FROM event_relation_claim_links
                        WHERE cause_event_id = :cause AND effect_event_id = :effect
                        """)
                        .param("cause", causeEventId)
                        .param("effect", targetEventId)
                        .query(String.class)
                        .single())
                .contains(claimId.toString())
                .contains("REPORTER_AS_CAUSE");
        assertThat(linkMessages(causeEventId, targetEventId))
                .as("a deferred link reaches no candidate")
                .isEmpty();
        var pair = new EventPairRequest(causeEventId, targetEventId);
        assertThat(contextReader.findRelationClaims(List.of(pair)))
                .singleElement()
                .satisfies(set -> assertThat(set.claims())
                        .as("a deferred claim never reaches a model")
                        .isEmpty());
    }

    @Test
    void selfSourcedCauseIsDeferredOnceAnIndependentReportDatesItLater() {
        // "Solana fell on Oct 23 because the SEC sued Binance": the claimed lawsuit is known only from this article.
        var causeMentionId = saveMention(EventType.ACQUISITION);
        var effectMentionId = saveMentionInRun(runOf(causeMentionId), EventType.ACQUISITION, 1);
        var claimId = saveRelationClaim(causeMentionId, effectMentionId, false);
        // Own participants: other tests of this class leave ACQUISITION events with the shared fixture IDs.
        var plaintiff = UUID.randomUUID();
        var defendant = UUID.randomUUID();
        var causeEventId =
                createEventFor(causeMentionId, timedAcquisition("2026-10-23T00:00:00Z", plaintiff, defendant));
        var effectEventId = createEventFor(
                effectMentionId, timedAcquisition("2026-10-23T00:00:00Z", UUID.randomUUID(), UUID.randomUUID()));

        assertThat(link(causeEventId, effectEventId).status())
                .as("a self-sourced cause alone is kept: its own report may simply be missing")
                .isEqualTo("ACTIVE");

        var reportMentionId = saveMention(EventType.ACQUISITION);
        jdbcClient
                .sql("""
                        UPDATE articles SET published_at = :publishedAt
                        WHERE id = (SELECT run.article_id FROM event_mentions mention
                                    JOIN event_extraction_runs run ON run.id = mention.extraction_run_id
                                    WHERE mention.id = :mentionId)
                        """)
                .param("publishedAt", OffsetDateTime.parse("2026-10-27T12:00:00Z"))
                .param("mentionId", reportMentionId)
                .update();
        createEventFor(reportMentionId, timedAcquisition("2026-10-27T00:00:00Z", plaintiff, defendant));

        assertThat(link(causeEventId, effectEventId).status()).isEqualTo("DEFERRED");
        assertThat(jdbcClient
                        .sql("""
                        SELECT deferred_claims::text FROM event_relation_claim_links
                        WHERE cause_event_id = :cause AND effect_event_id = :effect
                        """)
                        .param("cause", causeEventId)
                        .param("effect", effectEventId)
                        .query(String.class)
                        .single())
                .contains(claimId.toString())
                .contains("CAUSE_POSTDATES_CLAIM");
        var pair = new EventPairRequest(causeEventId, effectEventId);
        assertThat(contextReader.findRelationClaims(List.of(pair)))
                .singleElement()
                .satisfies(set -> assertThat(set.claims())
                        .as("a deferred claim never reaches a model")
                        .isEmpty());
    }

    private UUID saveMentionInRun(UUID runId, EventType eventType, int index) {
        var mentionId = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO event_mentions (
                            id, extraction_run_id, mention_index, event_type, statement, modality,
                            arguments, event_time, evidence
                        ) VALUES (
                            :id, :runId, :index, :eventType, 'Resolution writer mention', 'OCCURRED',
                            CAST('[]' AS JSONB), CAST('{}' AS JSONB), CAST('[{}]' AS JSONB)
                        )
                        """)
                .param("id", mentionId)
                .param("runId", runId)
                .param("index", index)
                .param("eventType", eventType.name())
                .update();
        return mentionId;
    }

    private UUID createEventFor(UUID mentionId, MentionResolutionFacts facts) {
        var eventId = UUID.randomUUID();
        writer.write(new EventResolutionWriteCommand(
                UUID.randomUUID(),
                mentionId,
                "resolution-run-v1",
                facts,
                Optional.of(emptySnapshot(mentionId)),
                List.of(),
                false,
                decisionPolicy.decide(facts, List.of(), false),
                Optional.of(new CanonicalEventDraft(
                        eventId,
                        facts.eventType(),
                        facts.time(),
                        facts.identities(),
                        EventLifecycleStatus.OCCURRED,
                        "canonical-event-constraints-v1")),
                UUID.randomUUID(),
                UUID.randomUUID()));
        return eventId;
    }

    private static MentionResolutionFacts timedAcquisition(String day, UUID buyer, UUID target) {
        var start = Instant.parse(day);
        return new MentionResolutionFacts(
                EventType.ACQUISITION,
                new NormalizedEventTime(
                        EventTimeKind.EXACT,
                        TimeGranularity.DAY,
                        Optional.of(new CanonicalTimeInterval(start, start.plus(Duration.ofDays(1)))),
                        "event-time-normalization-v1"),
                new ConfirmedIdentityFacts(
                        "identity-resolution-v1",
                        Map.of(EventArgumentRole.BUYER, Set.of(buyer), EventArgumentRole.TARGET, Set.of(target)),
                        Set.of()),
                EventLifecycleStatus.OCCURRED);
    }

    @Test
    void supersedingTheClaimingRunRemovesItsLink() {
        var causeMentionId = saveMention(EventType.ACQUISITION);
        var effectMentionId = saveMention(EventType.ACQUISITION);
        var causeEventId = saveEvent(1);
        var targetEventId = createEvent();
        saveAssignment(causeMentionId, causeEventId, 0);
        saveAssignment(effectMentionId, saveEvent(1), 0);
        saveRelationClaim(causeMentionId, effectMentionId, false);
        attachToEvent(effectMentionId, activeMentionOf(targetEventId), targetEventId, 1);
        var newerRunId = runOf(saveMention(EventType.ACQUISITION));

        extractionResults.recordSupersession(runOf(causeMentionId), newerRunId, UUID.randomUUID());
        extractionResults.recordSupersession(runOf(causeMentionId), newerRunId, UUID.randomUUID());

        assertThat(link(causeEventId, targetEventId).status()).isEqualTo("REMOVED");
        assertThat(linkMessages(causeEventId, targetEventId)).containsExactly("ACTIVE:1", "REMOVED:2");
    }

    @Test
    void supersededMentionsLeaveTheirEventsAndAreNeverReattached() {
        var eventId = createEvent();
        var replaced = activeMentionOf(eventId);
        var current = saveMention(EventType.ACQUISITION);
        attachToEvent(current, replaced, eventId, 1);
        var versionBefore = eventMembershipVersion(eventId);
        var newerRunId = runOf(saveMention(EventType.ACQUISITION));

        extractionResults.recordSupersession(runOf(replaced), newerRunId, UUID.randomUUID());

        assertThat(activeMentionOf(eventId)).isEqualTo(current);
        assertThat(eventMembershipVersion(eventId)).isEqualTo(versionBefore + 1);
        assertThat(jdbcClient
                        .sql("""
                        SELECT count(*) FROM outbox_events
                        WHERE event_type = 'canonical-event.changed' AND aggregate_id = :eventId
                          AND aggregate_version = :version
                        """)
                        .param("eventId", eventId)
                        .param("version", versionBefore + 1)
                        .query(Long.class)
                        .single())
                .isEqualTo(1);

        // A late resolution of the replaced mention records nothing and assigns nothing.
        var decisionsBefore = count("event_resolution_decisions", "mention_id", replaced);
        var late = writer.write(new EventResolutionWriteCommand(
                UUID.randomUUID(),
                replaced,
                "resolution-late-v1",
                acquisitionFacts(),
                Optional.of(emptySnapshot(replaced)),
                List.of(),
                false,
                decisionPolicy.decide(acquisitionFacts(), List.of(), false),
                Optional.of(new CanonicalEventDraft(
                        UUID.randomUUID(),
                        EventType.ACQUISITION,
                        acquisitionFacts().time(),
                        acquisitionFacts().identities(),
                        EventLifecycleStatus.OCCURRED,
                        "canonical-event-constraints-v1")),
                UUID.randomUUID(),
                UUID.randomUUID()));

        assertThat(late.outcome()).isEqualTo(EventResolutionOutcome.DEFER_AMBIGUOUS);
        assertThat(count("event_resolution_decisions", "mention_id", replaced)).isEqualTo(decisionsBefore);
        assertThat(jdbcClient
                        .sql("SELECT count(*) FROM event_mention_assignments WHERE mention_id = :id AND active")
                        .param("id", replaced)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    @Test
    void sweepDetachesMentionsOfRunsSupersededBeforeDetachingExisted() {
        var eventId = saveEvent(1);
        var stale = saveMention(EventType.ACQUISITION);
        saveAssignment(stale, eventId, 0);
        jdbcClient
                .sql("""
                        INSERT INTO event_extraction_run_supersessions (superseded_run_id, superseding_run_id, request_event_id)
                        VALUES (:old, :new, :request)
                        """)
                .param("old", runOf(stale))
                .param("new", runOf(saveMention(EventType.ACQUISITION)))
                .param("request", UUID.randomUUID())
                .update();

        Integer detached = transactions.execute(status -> writer.detachSupersededMentions(1_000, UUID.randomUUID()));
        assertThat(detached).isGreaterThanOrEqualTo(1);

        assertThat(jdbcClient
                        .sql("SELECT count(*) FROM event_mention_assignments WHERE mention_id = :id AND active")
                        .param("id", stale)
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(eventMembershipVersion(eventId)).isEqualTo(2);
    }

    private record LinkRow(
            String status, List<UUID> claimIds, String strongestKind, int publisherCount, long version) {}

    @Test
    void resolvingTheOpenPropositionSidePromotesTheSameOpenBinding() {
        var causeMentionId = saveMention(EventType.ACQUISITION);
        var effectMentionId = saveMentionInRun(runOf(causeMentionId), EventType.ACQUISITION, 1);
        var claimId = saveProposition(causeMentionId, effectMentionId);
        var causeEventId = createEventFor(
                causeMentionId, timedAcquisition("2026-11-02T00:00:00Z", UUID.randomUUID(), UUID.randomUUID()));

        assertThat(pendingStatus(claimId)).isEqualTo("PENDING_EFFECT_BINDING");

        var admissibleEffect = createEvent();
        jdbcClient
                .sql("""
                UPDATE event_relation_proposition_pending
                SET admissible_event_ids = ARRAY(SELECT CAST(:effect AS UUID))
                WHERE proposition_id = :id
                """)
                .param("effect", admissibleEffect)
                .param("id", claimId)
                .update();
        var pendingPair = new EventPairRequest(causeEventId, admissibleEffect);
        assertThat(contextReader.findRelationClaims(List.of(pendingPair)))
                .singleElement()
                .satisfies(set -> assertThat(set.claims())
                        .singleElement()
                        .satisfies(claim -> assertThat(claim.claimId()).isEqualTo(claimId)));
        assertThat(jdbcClient
                        .sql("""
                SELECT count(*) FROM event_relation_proposition_links
                WHERE cause_event_id = :cause AND effect_event_id = :effect AND status = 'ACTIVE'
                """)
                        .param("cause", causeEventId)
                        .param("effect", admissibleEffect)
                        .query(Long.class)
                        .single())
                .isZero();

        var effectEventId = createEventFor(
                effectMentionId, timedAcquisition("2026-11-13T00:00:00Z", UUID.randomUUID(), UUID.randomUUID()));

        assertThat(jdbcClient.sql("""
                        SELECT state || ':' || COALESCE(cause_event_id::text, '-') || '->'
                            || COALESCE(effect_event_id::text, '-')
                        FROM event_relation_proposition_binding_versions
                        WHERE proposition_id=:id AND current
                        """).param("id", claimId).query(String.class).single())
                .isEqualTo("BOUND:" + causeEventId + "->" + effectEventId);
        assertThat(pendingStatus(claimId)).isEqualTo("PROMOTED");
        assertThat(jdbcClient
                        .sql("""
                        SELECT status FROM event_relation_proposition_links
                        WHERE cause_event_id = :cause AND effect_event_id = :effect
                        """)
                        .param("cause", causeEventId)
                        .param("effect", effectEventId)
                        .query(String.class)
                        .single())
                .isEqualTo("ACTIVE");
        assertThat(jdbcClient.sql("""
                        SELECT count(*) FROM outbox_events
                        WHERE event_type = 'event-relation-proposition-pending.changed'
                          AND aggregate_id = (
                              SELECT id FROM event_relation_proposition_pending WHERE proposition_id = :id
                          )
                          AND payload::text LIKE '%PROMOTED%'
                        """).param("id", claimId).query(Long.class).single())
                .isEqualTo(1);
        assertThat(jdbcClient
                        .sql("""
                        SELECT (payload->'source'->>'kind') || '->' || (payload->'target'->>'kind')
                        FROM outbox_events
                        WHERE event_type='open-causal-proposition.changed'
                          AND payload->>'propositionId'=:id
                        ORDER BY aggregate_version DESC LIMIT 1
                        """)
                        .param("id", claimId.toString())
                        .query(String.class)
                        .single())
                .isEqualTo("EVENT->EVENT");
        assertThat(jdbcClient
                        .sql("""
                        SELECT count(DISTINCT aggregate_id)
                        FROM outbox_events
                        WHERE event_type='open-causal-proposition.changed'
                          AND payload->>'propositionId'=:id
                        """)
                        .param("id", claimId.toString())
                        .query(Long.class)
                        .single())
                .as("one extracted proposition keeps one open binding through endpoint promotion")
                .isEqualTo(1L);
        assertThat(jdbcClient
                        .sql("""
                        SELECT aggregate_version
                        FROM outbox_events
                        WHERE event_type='open-causal-proposition.changed'
                          AND payload->>'propositionId'=:id
                        ORDER BY aggregate_version
                        """)
                        .param("id", claimId.toString())
                        .query(Long.class)
                        .list())
                .isSorted()
                .doesNotHaveDuplicates();
    }

    private String pendingStatus(UUID propositionId) {
        return jdbcClient
                .sql("SELECT status FROM event_relation_proposition_pending WHERE proposition_id = :id")
                .param("id", propositionId)
                .query(String.class)
                .single();
    }

    private UUID saveProposition(UUID causeMentionId, UUID effectMentionId) {
        var claimId = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO event_relation_claims (
                            id, extraction_run_id, claim_index, cause_mention_id, effect_mention_id, kind, cue,
                            attribution, hedged, negated, evidence, contract_version, author_presents_as_explanation,
                            polarity, extractor_contract_version
                        ) VALUES (
                            :id, :runId, 0, :cause, :effect, NULL, NULL,
                            'AUTHOR', FALSE, FALSE, CAST('[{"segmentId":"P001","quote":"triggered"}]' AS JSONB),
                            2, TRUE, 'SUPPORTS', 'event-extraction-prompt-v9'
                        )
                        """)
                .param("id", claimId)
                .param("runId", runOf(causeMentionId))
                .param("cause", causeMentionId)
                .param("effect", effectMentionId)
                .update();
        jdbcClient
                .sql("""
                INSERT INTO event_relation_proposition_endpoints(
                    proposition_id,side,endpoint_version,mention_id,endpoint_key,source_evidence,
                    unresolved_reason,material_fingerprint,supersedes_version,current)
                VALUES
                    (:id,'CAUSE',1,:cause,:causeKey,'[]',NULL,:causeMaterial,NULL,TRUE),
                    (:id,'EFFECT',1,:effect,:effectKey,'[]',NULL,:effectMaterial,NULL,TRUE)
                """)
                .param("id", claimId)
                .param("cause", causeMentionId)
                .param("effect", effectMentionId)
                .param("causeKey", "a".repeat(64))
                .param("effectKey", "b".repeat(64))
                .param("causeMaterial", "c".repeat(64))
                .param("effectMaterial", "d".repeat(64))
                .update();
        return claimId;
    }

    private UUID saveRelationClaim(UUID causeMentionId, UUID effectMentionId, boolean negated) {
        var claimId = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO event_relation_claims (
                            id, extraction_run_id, claim_index, cause_mention_id, effect_mention_id, kind, cue,
                            attribution, hedged, negated, evidence
                        ) VALUES (
                            :id, :runId, :claimIndex, :cause, :effect, 'EXPLICIT', 'triggered',
                            'AUTHOR', FALSE, :negated, CAST('[{"segmentId":"P001","quote":"triggered"}]' AS JSONB)
                        )
                        """)
                .param("id", claimId)
                .param("runId", runOf(causeMentionId))
                .param("claimIndex", negated ? 1 : 0)
                .param("cause", causeMentionId)
                .param("effect", effectMentionId)
                .param("negated", negated)
                .update();
        return claimId;
    }

    private UUID activeMentionOf(UUID eventId) {
        return jdbcClient
                .sql("SELECT mention_id FROM event_mention_assignments WHERE event_id = :id AND active")
                .param("id", eventId)
                .query(UUID.class)
                .single();
    }

    private UUID runOf(UUID mentionId) {
        return jdbcClient
                .sql("SELECT extraction_run_id FROM event_mentions WHERE id = :id")
                .param("id", mentionId)
                .query(UUID.class)
                .single();
    }

    private LinkRow link(UUID causeEventId, UUID effectEventId) {
        return jdbcClient
                .sql("""
                        SELECT status, claim_ids, strongest_kind, publisher_count, version
                        FROM event_relation_claim_links
                        WHERE cause_event_id = :cause AND effect_event_id = :effect
                        """)
                .param("cause", causeEventId)
                .param("effect", effectEventId)
                .query((row, rowNumber) -> new LinkRow(
                        row.getString("status"),
                        List.of((UUID[]) row.getArray("claim_ids").getArray()),
                        row.getString("strongest_kind"),
                        row.getInt("publisher_count"),
                        row.getLong("version")))
                .single();
    }

    private List<String> linkMessages(UUID causeEventId, UUID effectEventId) {
        return jdbcClient
                .sql("""
                        SELECT payload->>'status' || ':' || aggregate_version
                        FROM outbox_events
                        WHERE event_type = 'event-relation-claim.changed'
                          AND topic = 'event-relation-claim.changed.v1'
                          AND payload->>'causeEventId' = :cause
                          AND payload->>'effectEventId' = :effect
                        ORDER BY aggregate_version
                        """)
                .param("cause", causeEventId.toString())
                .param("effect", effectEventId.toString())
                .query(String.class)
                .list();
    }

    @Test
    void attachesAndIncrementsMembershipWithOptimisticCheck() {
        var sourceMentionId = saveMention(EventType.ACQUISITION);
        var supportingMentionId = saveMention(EventType.ACQUISITION);
        var eventId = saveEvent(3);
        var supportingAssignmentId = saveAssignment(supportingMentionId, eventId, 0);
        var facts = acquisitionFacts();
        var evidence = candidateEvidence(sourceMentionId, supportingMentionId, supportingAssignmentId, eventId, 3);
        var evaluation = admissible(eventId, 3);
        var decision = decisionPolicy.decide(facts, List.of(evaluation), false);
        var command = command(sourceMentionId, facts, evidence, evaluation, decision);

        var result = writer.write(command);

        assertThat(result.outcome()).isEqualTo(ATTACH_EXISTING);
        assertThat(result.resolvedEventId()).contains(eventId);
        assertThat(result.resultingMembershipVersion()).contains(4L);
        assertThat(eventMembershipVersion(eventId)).isEqualTo(4);
        assertThat(count("event_mention_assignments", "mention_id", sourceMentionId))
                .isEqualTo(1);
    }

    @Test
    void staleAttachRollsBackWithoutAssignmentOrDecision() {
        var sourceMentionId = saveMention(EventType.ACQUISITION);
        var supportingMentionId = saveMention(EventType.ACQUISITION);
        var eventId = saveEvent(4);
        var supportingAssignmentId = saveAssignment(supportingMentionId, eventId, 0);
        var facts = acquisitionFacts();
        var evidence = candidateEvidence(sourceMentionId, supportingMentionId, supportingAssignmentId, eventId, 3);
        var evaluation = admissible(eventId, 3);
        var decision = decisionPolicy.decide(facts, List.of(evaluation), false);
        var command = command(sourceMentionId, facts, evidence, evaluation, decision);

        assertThatThrownBy(() -> writer.write(command)).isInstanceOf(StaleEventMembershipException.class);
        assertThat(eventMembershipVersion(eventId)).isEqualTo(4);
        assertThat(count("event_mention_assignments", "mention_id", sourceMentionId))
                .isZero();
        assertThat(count("event_resolution_decisions", "mention_id", sourceMentionId))
                .isZero();
    }

    @Test
    void persistsDeferredDecisionWithoutEventOrAssignment() {
        var mentionId = saveMention(EventType.ACQUISITION);
        var facts = missingTargetFacts();
        var decision = decisionPolicy.decide(facts, List.of(), false);
        var command = new EventResolutionWriteCommand(
                UUID.randomUUID(),
                mentionId,
                "resolution-run-v1",
                facts,
                Optional.empty(),
                List.of(),
                false,
                decision,
                Optional.empty());

        var result = writer.write(command);

        assertThat(result.outcome()).isEqualTo(DEFER_AMBIGUOUS);
        assertThat(result.resolvedEventId()).isEmpty();
        assertThat(result.assignmentId()).isEmpty();
        assertThat(count("event_mention_assignments", "mention_id", mentionId)).isZero();
        assertThat(jdbcClient
                        .sql("""
                        SELECT outcome
                        FROM event_resolution_decisions
                        WHERE mention_id = :mentionId
                        """)
                        .param("mentionId", mentionId)
                        .query(String.class)
                        .single())
                .isEqualTo(DEFER_AMBIGUOUS.name());
    }

    @Test
    void deferredUnresolvedCauseKeepsAnAdmissibleCandidateWithoutAnEdge() {
        var effectMentionId = saveMention(EventType.ACQUISITION);
        var effectEventId = saveEvent(1);
        saveAssignment(effectMentionId, effectEventId, 0);
        var causeMentionId = saveMention(EventType.ACQUISITION);
        var claimId = saveRelationClaim(causeMentionId, effectMentionId, false);
        jdbcClient.sql("""
                UPDATE event_relation_claims SET
                    contract_version = 2, kind = NULL, cue = NULL, author_presents_as_explanation = TRUE,
                    polarity = 'SUPPORTS', extractor_contract_version = 'relation-proposition-v2'
                WHERE id = :id
                """).param("id", claimId).update();
        var keptEventId = saveEvent(1);
        var rejectedEventId = saveEvent(1);
        var keptMentionId = saveMention(EventType.ACQUISITION);
        var rejectedMentionId = saveMention(EventType.ACQUISITION);
        var keptAssignment = saveAssignment(keptMentionId, keptEventId, 0);
        var rejectedAssignment = saveAssignment(rejectedMentionId, rejectedEventId, 0);
        var keptHit = new RetrievedMentionCandidate(keptMentionId, 0.95, 1);
        var rejectedHit = new RetrievedMentionCandidate(rejectedMentionId, 0.90, 2);
        var snapshot = new CandidateRetrievalSnapshot(
                identity(causeMentionId),
                EventType.ACQUISITION,
                retrievalPolicy(),
                List.of(keptHit, rejectedHit),
                List.of(
                        new CandidateEvent(
                                keptEventId,
                                List.of(new SupportingMention(keptMentionId, 0.95, 1, keptAssignment, 0)),
                                0.95,
                                1,
                                1),
                        new CandidateEvent(
                                rejectedEventId,
                                List.of(new SupportingMention(rejectedMentionId, 0.90, 2, rejectedAssignment, 0)),
                                0.90,
                                2,
                                1)),
                List.of());
        var unknown = new CandidateEventEvaluation(
                keptEventId,
                1,
                ResolutionCheck.pass(TYPE_MATCH),
                ResolutionCheck.unknown(TIME_UNKNOWN),
                ResolutionCheck.pass(PARTICIPANT_MATCH),
                ResolutionCheck.pass(LOCATION_NOT_REQUIRED),
                ResolutionCheck.pass(LIFECYCLE_COMPATIBLE),
                CandidateEvaluationStatus.UNKNOWN);
        var rejected = new CandidateEventEvaluation(
                rejectedEventId,
                1,
                ResolutionCheck.fail(TYPE_CONFLICT),
                ResolutionCheck.pass(TIME_OVERLAP),
                ResolutionCheck.pass(PARTICIPANT_MATCH),
                ResolutionCheck.pass(LOCATION_NOT_REQUIRED),
                ResolutionCheck.pass(LIFECYCLE_COMPATIBLE),
                CandidateEvaluationStatus.REJECTED);
        var facts = missingTargetFacts();
        var command = new EventResolutionWriteCommand(
                UUID.randomUUID(),
                causeMentionId,
                "resolution-run-v1",
                facts,
                Optional.of(snapshot),
                List.of(unknown, rejected),
                false,
                decisionPolicy.decide(facts, List.of(), false),
                Optional.empty());

        var written = writer.write(command);

        assertThat(written.outcome()).isEqualTo(DEFER_AMBIGUOUS);
        assertThat(written.resolvedEventId()).isEmpty();
        assertThat(count("event_mention_assignments", "mention_id", causeMentionId))
                .isZero();
        assertThat(jdbcClient.sql("""
                SELECT status || ':' || unresolved_side || ':' || admissible_event_ids::text
                FROM event_relation_proposition_pending WHERE proposition_id = :id
                """).param("id", claimId).query(String.class).single())
                .isEqualTo("PENDING_CAUSE_BINDING:CAUSE:{" + keptEventId + "}");
        assertThat(jdbcClient
                        .sql("""
                SELECT count(*) FROM event_relation_proposition_links
                WHERE effect_event_id = :effect
                """)
                        .param("effect", effectEventId)
                        .query(Long.class)
                        .single())
                .isZero();
        var published = jdbcClient
                .sql("""
                SELECT count(*) FROM outbox_events
                WHERE event_type = 'event-relation-proposition-pending.changed'
                  AND payload::text LIKE :claim
                """)
                .param("claim", "%" + claimId + "%")
                .query(Long.class)
                .single();
        assertThat(published).isEqualTo(1);

        var replay = writer.write(command);
        assertThat(replay.outcome()).isEqualTo(DEFER_AMBIGUOUS);
        assertThat(jdbcClient
                        .sql("SELECT version FROM event_relation_proposition_pending WHERE proposition_id = :id")
                        .param("id", claimId)
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        assertThat(jdbcClient
                        .sql("""
                SELECT count(*) FROM outbox_events
                WHERE event_type = 'event-relation-proposition-pending.changed'
                  AND payload::text LIKE :claim
                """)
                        .param("claim", "%" + claimId + "%")
                        .query(Long.class)
                        .single())
                .isEqualTo(published);
    }

    @Test
    void createsPlannedEventAndAdvancesLifecycleWithoutDowngrade() {
        var plannedMentionId = saveMention(EventType.ACQUISITION, EventModality.PLANNED);
        var facts = acquisitionFacts();
        var eventId = UUID.randomUUID();
        var created = writer.write(new EventResolutionWriteCommand(
                UUID.randomUUID(),
                plannedMentionId,
                "lifecycle-resolution-v1",
                facts,
                Optional.of(emptySnapshot(plannedMentionId)),
                List.of(),
                false,
                decisionPolicy.decide(facts, List.of(), false),
                Optional.of(new CanonicalEventDraft(
                        eventId,
                        facts.eventType(),
                        facts.time(),
                        facts.identities(),
                        EventLifecycleStatus.PLANNED,
                        "canonical-event-constraints-v3"))));
        assertThat(created.outcome()).isEqualTo(CREATE_NEW);
        assertThat(lifecycle(eventId)).isEqualTo("PLANNED");

        attachToEvent(saveMention(EventType.ACQUISITION, EventModality.OCCURRED), plannedMentionId, eventId, 1);
        assertThat(lifecycle(eventId)).isEqualTo("OCCURRED");

        attachToEvent(saveMention(EventType.ACQUISITION, EventModality.PLANNED), plannedMentionId, eventId, 2);
        assertThat(lifecycle(eventId)).isEqualTo("OCCURRED");
        assertThat(jdbcClient
                        .sql("""
                        SELECT lifecycle_status
                        FROM event_constraint_snapshots
                        WHERE event_id = :eventId
                        ORDER BY snapshot_version
                        """)
                        .param("eventId", eventId)
                        .query(String.class)
                        .list())
                .containsExactly("PLANNED", "OCCURRED", "OCCURRED");
        assertThat(jdbcClient
                        .sql("""
                        SELECT canonical_constraints->>'lifecycleStatus'
                        FROM events
                        WHERE id = :eventId
                        """)
                        .param("eventId", eventId)
                        .query(String.class)
                        .single())
                .isEqualTo("OCCURRED");
    }

    @Test
    void refreshesEventWhoseStoredSourceFactsPredateLifecycle() {
        var plannedMentionId = saveMention(EventType.ACQUISITION, EventModality.PLANNED);
        var facts = acquisitionFacts();
        var eventId = UUID.fromString("fffffffe" + UUID.randomUUID().toString().substring(8));
        writer.write(new EventResolutionWriteCommand(
                UUID.randomUUID(),
                plannedMentionId,
                "legacy-lifecycle-resolution-v1",
                facts,
                Optional.of(emptySnapshot(plannedMentionId)),
                List.of(),
                false,
                decisionPolicy.decide(facts, List.of(), false),
                Optional.of(new CanonicalEventDraft(
                        eventId,
                        facts.eventType(),
                        facts.time(),
                        facts.identities(),
                        EventLifecycleStatus.PLANNED,
                        "canonical-event-constraints-v3"))));
        // Decisions written before V12 carry no lifecycle in source_facts.
        jdbcClient.sql("""
                        UPDATE event_resolution_decisions
                        SET source_facts = source_facts - 'lifecycle'
                        WHERE mention_id = :mentionId
                        """).param("mentionId", plannedMentionId).update();

        attachToEvent(saveMention(EventType.ACQUISITION, EventModality.OCCURRED), plannedMentionId, eventId, 1);

        assertThat(lifecycle(eventId)).isEqualTo("OCCURRED");
    }

    @Test
    void graphExportPagesOneStableSnapshotWithWatermarkAndPageFingerprint() {
        var first = createEvent();
        var handle = graphExport.open();
        try {
            var before = readGraphExport(handle.exportId(), handle.watermark());
            assertThat(before)
                    .contains(first)
                    .doesNotHaveDuplicates()
                    .isSortedAccordingTo(Comparator.comparing(UUID::toString));
            assertThat(before).hasSize((int) (long) jdbcClient
                    .sql("SELECT count(*) FROM events WHERE id > :start")
                    .param("start", GRAPH_EXPORT_RANGE)
                    .query(Long.class)
                    .single());

            var later = createEvent();

            assertThat(readGraphExport(handle.exportId(), handle.watermark()))
                    .isEqualTo(before)
                    .doesNotContain(later);
            var fresh = graphExport.open();
            try {
                assertThat(fresh.watermark()).isNotEqualTo(handle.watermark());
                assertThat(readGraphExport(fresh.exportId(), fresh.watermark())).contains(first, later);
            } finally {
                graphExport.close(fresh.exportId());
            }
        } finally {
            graphExport.close(handle.exportId());
        }
        assertThatThrownBy(
                        () -> graphExport.read(handle.exportId(), cursorAt(handle.exportId(), GRAPH_EXPORT_RANGE), 1))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void graphExportReturnsEmptyLastPageAndRejectsForeignCursor() {
        createEvent();
        createEvent();
        var first = graphExport.open();
        var second = graphExport.open();
        try {
            var empty = graphExport.read(
                    first.exportId(),
                    cursorAt(first.exportId(), UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff")),
                    10);
            assertThat(empty.items()).isEmpty();
            assertThat(empty.nextCursor()).isNull();
            assertThat(empty.pageFingerprint()).matches("[0-9a-f]{64}");

            var page = graphExport.read(first.exportId(), cursorAt(first.exportId(), GRAPH_EXPORT_RANGE), 1);
            assertThat(page.items()).hasSize(1);
            for (var type : List.of(EventGraphSnapshot.ArticleNode.class, EventGraphSnapshot.MentionEdge.class)) {
                assertThat(Arrays.stream(type.getRecordComponents()).map(RecordComponent::getName))
                        .doesNotContain("text", "content", "body", "statement", "rationale");
            }
            assertThatThrownBy(() -> graphExport.read(second.exportId(), page.nextCursor(), 1))
                    .isInstanceOf(IllegalArgumentException.class);
        } finally {
            graphExport.close(first.exportId());
            graphExport.close(second.exportId());
        }
    }

    @Test
    void graphSnapshotReaderReturnsExactHistoricalVersion() {
        var eventId = createEvent();
        var first = graphSnapshotReader.findLatest(eventId).orElseThrow();
        graphSnapshotHistory.record(first);
        jdbcClient.sql("""
                UPDATE events SET membership_version=membership_version + 1, updated_at=CURRENT_TIMESTAMP
                WHERE id=:eventId
                """).param("eventId", eventId).update();
        jdbcClient.sql("""
                INSERT INTO event_constraint_snapshots(event_id, snapshot_version, membership_version,
                    canonical_type, canonical_constraints, consistency_status, lifecycle_status,
                    resolution_decision_id)
                SELECT event.id,
                       (SELECT max(snapshot_version) + 1 FROM event_constraint_snapshots WHERE event_id=event.id),
                       event.membership_version, event.canonical_type, event.canonical_constraints,
                       event.consistency_status, event.lifecycle_status, NULL
                FROM events event WHERE event.id=:eventId
                """).param("eventId", eventId).update();
        var second = graphSnapshotReader.findLatest(eventId).orElseThrow();
        graphSnapshotHistory.record(second);

        assertThat(second.snapshotVersion()).isGreaterThan(first.snapshotVersion());
        assertThat(graphSnapshotReader.findVersion(eventId, first.snapshotVersion()))
                .contains(first);
        assertThat(graphSnapshotReader.findVersion(eventId, second.snapshotVersion()))
                .contains(second);
    }

    /**
     * Graph export tests create Events in their own id range and page from there: the shared test
     * database also holds legacy fixture rows (EventLifecycleMigrationIT) whose facts are unreadable.
     */
    private static final UUID GRAPH_EXPORT_RANGE = UUID.fromString("fffffffe-0000-0000-0000-000000000000");

    /** Opaque cursor positioned at the graph export test range; it pins the format only in these tests. */
    private static String cursorAt(String exportId, UUID after) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString((exportId + "/" + after).getBytes());
    }

    private List<UUID> readGraphExport(String exportId, String watermark) {
        var ids = new ArrayList<UUID>();
        String cursor = cursorAt(exportId, GRAPH_EXPORT_RANGE);
        do {
            var page = graphExport.read(exportId, cursor, 2);
            assertThat(page.items().size()).isLessThanOrEqualTo(2);
            assertThat(page.watermark()).isEqualTo(watermark);
            assertThat(page.pageFingerprint()).matches("[0-9a-f]{64}");
            page.items().forEach(item -> ids.add(item.event().eventId()));
            cursor = page.nextCursor();
        } while (cursor != null);
        return ids;
    }

    private UUID createEvent() {
        var mentionId = saveMention(EventType.ACQUISITION);
        var facts = acquisitionFacts();
        var eventId = UUID.fromString("fffffffe" + UUID.randomUUID().toString().substring(8));
        writer.write(new EventResolutionWriteCommand(
                UUID.randomUUID(),
                mentionId,
                "resolution-run-v1",
                facts,
                Optional.of(emptySnapshot(mentionId)),
                List.of(),
                false,
                decisionPolicy.decide(facts, List.of(), false),
                Optional.of(new CanonicalEventDraft(
                        eventId,
                        facts.eventType(),
                        facts.time(),
                        facts.identities(),
                        EventLifecycleStatus.OCCURRED,
                        "canonical-event-constraints-v1")),
                UUID.randomUUID(),
                UUID.randomUUID()));
        return eventId;
    }

    private void attachToEvent(UUID sourceMentionId, UUID supportingMentionId, UUID eventId, long membershipVersion) {
        var supportingAssignmentId = jdbcClient
                .sql("""
                        SELECT id
                        FROM event_mention_assignments
                        WHERE mention_id = :mentionId AND active
                        """)
                .param("mentionId", supportingMentionId)
                .query(UUID.class)
                .single();
        var facts = acquisitionFacts();
        var evaluation = admissible(eventId, membershipVersion);
        var result = writer.write(command(
                sourceMentionId,
                facts,
                candidateEvidence(
                        sourceMentionId, supportingMentionId, supportingAssignmentId, eventId, membershipVersion),
                evaluation,
                decisionPolicy.decide(facts, List.of(evaluation), false)));
        assertThat(result.outcome()).isEqualTo(ATTACH_EXISTING);
    }

    private String lifecycle(UUID eventId) {
        return jdbcClient.sql("""
                        SELECT lifecycle_status
                        FROM events
                        WHERE id = :eventId
                        """).param("eventId", eventId).query(String.class).single();
    }

    private EventResolutionWriteCommand command(
            UUID mentionId,
            MentionResolutionFacts facts,
            CandidateRetrievalSnapshot snapshot,
            CandidateEventEvaluation evaluation,
            EventResolutionDecision decision) {
        return new EventResolutionWriteCommand(
                UUID.randomUUID(),
                mentionId,
                "resolution-run-v1",
                facts,
                Optional.of(snapshot),
                List.of(evaluation),
                false,
                decision,
                Optional.empty());
    }

    private CandidateRetrievalSnapshot candidateEvidence(
            UUID sourceMentionId, UUID supportingMentionId, UUID assignmentId, UUID eventId, long membershipVersion) {
        var hit = new RetrievedMentionCandidate(supportingMentionId, 0.95, 1);
        var supporting = new SupportingMention(supportingMentionId, 0.95, 1, assignmentId, 0);
        return new CandidateRetrievalSnapshot(
                identity(sourceMentionId),
                EventType.ACQUISITION,
                retrievalPolicy(),
                List.of(hit),
                List.of(new CandidateEvent(eventId, List.of(supporting), 0.95, 1, membershipVersion)),
                List.of());
    }

    private CandidateRetrievalSnapshot emptySnapshot(UUID sourceMentionId) {
        return new CandidateRetrievalSnapshot(
                identity(sourceMentionId), EventType.ACQUISITION, retrievalPolicy(), List.of(), List.of(), List.of());
    }

    private CandidateEventEvaluation admissible(UUID eventId, long membershipVersion) {
        return new CandidateEventEvaluation(
                eventId,
                membershipVersion,
                ResolutionCheck.pass(TYPE_MATCH),
                ResolutionCheck.pass(TIME_OVERLAP),
                ResolutionCheck.pass(PARTICIPANT_MATCH),
                ResolutionCheck.pass(LOCATION_NOT_REQUIRED),
                ResolutionCheck.pass(LIFECYCLE_COMPATIBLE),
                CandidateEvaluationStatus.ADMISSIBLE);
    }

    private CandidateRetrievalPolicy retrievalPolicy() {
        return new CandidateRetrievalPolicy(CandidateRetrievalPolicy.VERSION, 10, 100, 0.70);
    }

    private EventMentionEmbeddingIdentity identity(UUID mentionId) {
        return new EventMentionEmbeddingIdentity(
                mentionId,
                1,
                "event-mention-representation-v1",
                "a".repeat(64),
                "test-provider",
                "test-model",
                "test-model-v1");
    }

    private MentionResolutionFacts acquisitionFacts() {
        return facts(Map.of(EventArgumentRole.BUYER, Set.of(BUYER_ID), EventArgumentRole.TARGET, Set.of(TARGET_ID)));
    }

    private MentionResolutionFacts provisionalAcquisitionFacts() {
        return new MentionResolutionFacts(
                EventType.ACQUISITION,
                acquisitionFacts().time(),
                new ConfirmedIdentityFacts(
                        "identity-resolution-v1",
                        Map.of(EventArgumentRole.BUYER, Set.of(BUYER_ID), EventArgumentRole.TARGET, Set.of(TARGET_ID)),
                        Set.of(),
                        Set.of(BUYER_ID, TARGET_ID)),
                EventLifecycleStatus.OCCURRED);
    }

    private MentionResolutionFacts missingTargetFacts() {
        return facts(Map.of(EventArgumentRole.BUYER, Set.of(BUYER_ID)));
    }

    private MentionResolutionFacts facts(Map<EventArgumentRole, Set<UUID>> participants) {
        return new MentionResolutionFacts(
                EventType.ACQUISITION,
                new NormalizedEventTime(
                        EventTimeKind.EXACT,
                        TimeGranularity.DAY,
                        Optional.of(new CanonicalTimeInterval(
                                Instant.parse("2026-10-24T00:00:00Z"), Instant.parse("2026-10-25T00:00:00Z"))),
                        "event-time-normalization-v1"),
                new ConfirmedIdentityFacts("identity-resolution-v1", participants, Set.of()),
                EventLifecycleStatus.OCCURRED);
    }

    private UUID saveMention(EventType eventType) {
        return saveMention(eventType, EventModality.OCCURRED);
    }

    private UUID saveMention(EventType eventType, EventModality modality) {
        var articleId = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO articles (
                            id,
                            article_key,
                            publisher,
                            canonical_url,
                            title,
                            content,
                            content_fingerprint,
                            language,
                            published_at,
                            processing_state
                        )
                        VALUES (
                            :id,
                            :articleKey,
                            'Resolution test',
                            :canonicalUrl,
                            'Resolution writer test',
                            'Resolution writer test content',
                            :fingerprint,
                            'en',
                            :publishedAt,
                            'PROCESSING'
                        )
                        """)
                .param("id", articleId)
                .param("articleKey", hash(articleId.toString()))
                .param("canonicalUrl", "https://resolution.test/" + articleId)
                .param("fingerprint", hash("content" + articleId))
                .param("publishedAt", OffsetDateTime.parse("2026-10-24T08:00:00Z"))
                .update();

        var runId = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO event_extraction_runs (
                            id,
                            article_id,
                            content_hash,
                            segmenter_version,
                            extractor_version,
                            prompt_version,
                            schema_version,
                            model,
                            mention_count,
                            result
                        )
                        VALUES (
                            :id,
                            :articleId,
                            :contentHash,
                            'segmenter-v1',
                            'extractor-v1',
                            'prompt-v1',
                            'schema-v1',
                            'test-model',
                            1,
                            CAST('{}' AS JSONB)
                        )
                        """)
                .param("id", runId)
                .param("articleId", articleId)
                .param("contentHash", hash("run" + runId))
                .update();

        var mentionId = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO event_mentions (
                            id,
                            extraction_run_id,
                            mention_index,
                            event_type,
                            statement,
                            modality,
                            arguments,
                            event_time,
                            evidence
                        )
                        VALUES (
                            :id,
                            :runId,
                            0,
                            :eventType,
                            'Resolution writer mention',
                            :modality,
                            CAST('[]' AS JSONB),
                            CAST('{}' AS JSONB),
                            CAST('[{"startOffset":0,"endOffset":25,"text":"Resolution writer mention"}]' AS JSONB)
                        )
                        """)
                .param("id", mentionId)
                .param("runId", runId)
                .param("eventType", eventType.name())
                .param("modality", modality.name())
                .update();
        return mentionId;
    }

    private UUID saveEvent(long membershipVersion) {
        var eventId = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO events (
                            id,
                            canonical_type,
                            canonical_constraints,
                            membership_version,
                            lifecycle_status
                        )
                        VALUES (
                            :id,
                            'ACQUISITION',
                            CAST('{}' AS JSONB),
                            :membershipVersion,
                            'OCCURRED'
                        )
                        """)
                .param("id", eventId)
                .param("membershipVersion", membershipVersion)
                .update();
        return eventId;
    }

    private UUID saveAssignment(UUID mentionId, UUID eventId, long assignmentVersion) {
        var assignmentId = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO event_mention_assignments (
                            id,
                            mention_id,
                            event_id,
                            assignment_version,
                            resolution_policy_version,
                            active
                        )
                        VALUES (
                            :id,
                            :mentionId,
                            :eventId,
                            :assignmentVersion,
                            'seed-policy-v1',
                            TRUE
                        )
                        """)
                .param("id", assignmentId)
                .param("mentionId", mentionId)
                .param("eventId", eventId)
                .param("assignmentVersion", assignmentVersion)
                .update();
        return assignmentId;
    }

    private long eventMembershipVersion(UUID eventId) {
        return jdbcClient.sql("""
                        SELECT membership_version
                        FROM events
                        WHERE id = :eventId
                        """).param("eventId", eventId).query(Long.class).single();
    }

    private long count(String table, String column, UUID id) {
        var sql = "SELECT COUNT(*) FROM " + table + " WHERE " + column + " = :id";
        return jdbcClient.sql(sql).param("id", id).query(Long.class).single();
    }

    private static String hash(String value) {
        var suffix = UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8))
                .toString()
                .replace("-", "");
        return "a".repeat(64 - suffix.length()) + suffix;
    }
}
