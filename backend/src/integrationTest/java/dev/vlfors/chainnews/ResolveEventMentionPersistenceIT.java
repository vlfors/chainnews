package dev.vlfors.chainnews;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateOpenHypothesisStore;
import dev.vlfors.chainnews.candidates.targetsets.CandidateOpenHypothesisChanged;
import dev.vlfors.chainnews.causality.internal.application.analysis.HydrateOpenCandidate;
import dev.vlfors.chainnews.causality.internal.application.port.OpenCandidateIntakeStore;
import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFacts;
import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFactsBootstrapReader;
import dev.vlfors.chainnews.events.causalendpoints.OpenCausalPropositionChanged;
import dev.vlfors.chainnews.events.internal.adapter.messaging.JdbcEventMentionReprocessor;
import dev.vlfors.chainnews.events.internal.adapter.persistence.JdbcExtractionResultStore;
import dev.vlfors.chainnews.events.internal.application.entity.CanonicalEntityType;
import dev.vlfors.chainnews.events.internal.application.entity.EntityNameMatchKind;
import dev.vlfors.chainnews.events.internal.application.entity.ProvisionalNameVariants;
import dev.vlfors.chainnews.events.internal.application.entity.RegisterCanonicalEntity;
import dev.vlfors.chainnews.events.internal.application.entity.RegisterCanonicalEntityCommand;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgument;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionProgressionPolicy;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTimeKind;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTrigger;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReference;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractionResult;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionDisposition;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTime;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleRepairDiagnostics;
import dev.vlfors.chainnews.events.internal.application.extraction.RelationClaim;
import dev.vlfors.chainnews.events.internal.application.extraction.TimeGranularity;
import dev.vlfors.chainnews.events.internal.application.classification.EventMentionClassification;
import dev.vlfors.chainnews.events.internal.application.port.EntityResolutionStore;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionClassificationStore;
import dev.vlfors.chainnews.events.internal.application.port.ConfirmedIdentityFactsProvider;
import dev.vlfors.chainnews.events.internal.application.port.EventRelationClaimLinkRefresher;
import dev.vlfors.chainnews.events.internal.application.port.ProvisionalEventReader;
import dev.vlfors.chainnews.events.internal.application.resolution.ReconcileProvisionalEvents;
import dev.vlfors.chainnews.events.internal.application.resolution.ResolveEventMention;
import dev.vlfors.chainnews.events.internal.application.resolution.ResolveEventMentionCommand;
import dev.vlfors.chainnews.events.internal.application.resolution.aggregation.CanonicalConstraintAggregator;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.EventResolutionOutcome;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionPolicy;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.annotation.DirtiesContext;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(
        properties = {
            "chainnews.events.embedding.enabled=true",
            "chainnews.events.embedding.provider=ollama",
            "chainnews.events.embedding.model=test-embed-model",
            "chainnews.events.embedding.model-version=test-embed-model-v1",
            "chainnews.events.embedding.expected-dimensions=3",
            "chainnews.events.embedding.timeout=5s",
            "chainnews.events.retrieval.event-limit=10",
            "chainnews.events.retrieval.mention-pool-limit=100",
            "chainnews.events.retrieval.minimum-similarity=0.70",
            "chainnews.events.resolution.reprocessing.enabled=true",
            "chainnews.events.resolution.reprocessing.initial-delay=1h"
        })
@Import({TestcontainersConfiguration.class, ResolveEventMentionPersistenceIT.EmbeddingTestConfiguration.class})
@ActiveProfiles("test")
class ResolveEventMentionPersistenceIT {

    private static final UUID BUYER_ID = new UUID(0, 101);
    private static final UUID TARGET_ID = new UUID(0, 102);

    private final JdbcClient jdbcClient;
    private final JdbcExtractionResultStore extractionStore;
    private final ResolveEventMention resolveEventMention;
    private final EmbeddingModel embeddingModel;
    private final RegisterCanonicalEntity registerCanonicalEntity;
    private final ConfirmedIdentityFactsProvider identityFactsProvider;
    private final JdbcEventMentionReprocessor reprocessor;

    @Autowired
    private EntityResolutionStore entityStore;

    @Autowired
    private CanonicalEventFactsBootstrapReader factsBootstrapReader;

    @Autowired
    private EventMentionClassificationStore classificationStore;

    @Autowired
    private CandidateOpenHypothesisStore openCandidates;

    @Autowired
    private OpenCandidateIntakeStore openIntake;

    @Autowired
    private HydrateOpenCandidate openHydration;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ProvisionalEventReader provisionalEvents;

    @Autowired
    private EventRelationClaimLinkRefresher relationLinks;

    @Autowired
    ResolveEventMentionPersistenceIT(
            JdbcClient jdbcClient,
            JdbcExtractionResultStore extractionStore,
            ResolveEventMention resolveEventMention,
            EmbeddingModel embeddingModel,
            RegisterCanonicalEntity registerCanonicalEntity,
            ConfirmedIdentityFactsProvider identityFactsProvider,
            JdbcEventMentionReprocessor reprocessor) {
        this.jdbcClient = jdbcClient;
        this.extractionStore = extractionStore;
        this.resolveEventMention = resolveEventMention;
        this.embeddingModel = embeddingModel;
        this.registerCanonicalEntity = registerCanonicalEntity;
        this.identityFactsProvider = identityFactsProvider;
        this.reprocessor = reprocessor;
    }

    @Test
    void provisionalLegalFormVariantsFindTheExistingOrganization() {
        var type = CanonicalEntityType.ORGANIZATION;
        var base = entityStore.getOrCreateProvisional(UUID.randomUUID(), type, "Variant Widgets", "variant widgets");
        var variants = new ProvisionalNameVariants().variants(type, "variant widgets inc");

        assertThat(entityStore.findProvisionalByNames(type, variants)).contains(base);
        assertThat(entityStore.findProvisionalByNames(CanonicalEntityType.PERSON, variants))
                .isEmpty();

        var exact = entityStore.getOrCreateProvisional(
                UUID.randomUUID(), type, "Variant Widgets Inc", "variant widgets inc");
        assertThat(entityStore.findProvisionalByNames(type, variants))
                .as("the exact name wins")
                .contains(exact);
        assertThat(jdbcClient.sql("""
                SELECT pg_get_constraintdef(oid) FROM pg_constraint
                WHERE conname = 'mention_entity_resolutions_method'
                """).query(String.class).single()).contains("PROVISIONAL_VARIANT");
    }

    @Test
    void identifiersResolvePerVenueAndSubsidiaryRelationsAreAccepted() {
        var nyse = registerCanonicalEntity.execute(new RegisterCanonicalEntityCommand(
                UUID.randomUUID(), CanonicalEntityType.ASSET, "Identifier Test NYSE", new LinkedHashSet<>()));
        var lse = registerCanonicalEntity.execute(new RegisterCanonicalEntityCommand(
                UUID.randomUUID(), CanonicalEntityType.ASSET, "Identifier Test LSE", new LinkedHashSet<>()));
        for (var row : List.of(List.of(nyse.toString(), "NYSE"), List.of(lse.toString(), "LSE"))) {
            jdbcClient
                    .sql("""
                    INSERT INTO entity_identifiers (id, entity_id, scheme, venue, value, source)
                    VALUES (:id, CAST(:entityId AS UUID), 'TICKER', :venue, 'IDTEST', 'TEST')
                    """)
                    .param("id", UUID.randomUUID())
                    .param("entityId", row.get(0))
                    .param("venue", row.get(1))
                    .update();
        }
        jdbcClient
                .sql("""
                INSERT INTO entity_relations (id, from_entity_id, to_entity_id, relation_type, source)
                VALUES (:id, :from, :to, 'SUBSIDIARY_OF', 'TEST')
                """)
                .param("id", UUID.randomUUID())
                .param("from", nyse)
                .param("to", lse)
                .update();

        assertThat(entityStore.findIdentifierVariants("TICKER", null, "IDTEST"))
                .extracting(variant -> variant.entityId())
                .containsExactlyInAnyOrder(nyse, lse);
        assertThat(entityStore.findIdentifierVariants("TICKER", "LSE", "IDTEST"))
                .singleElement()
                .satisfies(variant -> {
                    assertThat(variant.entityId()).isEqualTo(lse);
                    assertThat(variant.matchKind()).isEqualTo(EntityNameMatchKind.IDENTIFIER);
                });
        assertThat(entityStore.findIdentifierVariants("TICKER", null, "NONE")).isEmpty();
    }

    @Test
    void createsThenAttachesAndReplaysThroughTheCompleteFlow() {
        clearInvocations(embeddingModel);
        var articleId = UUID.randomUUID();
        saveArticle(articleId);
        var runId = extractionStore.save(UUID.randomUUID(), extractionResult(articleId));
        var mentionIds =
                jdbcClient.sql("""
                        SELECT id
                        FROM event_mentions
                        WHERE extraction_run_id = :runId
                        ORDER BY mention_index
                        """).param("runId", runId).query(UUID.class).list();
        assertThat(jdbcClient.sql("""
                        SELECT COUNT(*)
                        FROM outbox_events
                        WHERE aggregate_type = 'EVENT_MENTION'
                          AND correlation_id = :runId
                          AND ingestion_run_id IS NULL
                          AND event_type = 'event-mention.resolution-requested'
                        """).param("runId", runId).query(Long.class).single())
                .isEqualTo(2L);
        registerCanonicalEntities();
        var firstIdentities = identityFactsProvider.findForMention(mentionIds.get(0));
        var secondIdentities = identityFactsProvider.findForMention(mentionIds.get(1));

        var created = resolveEventMention.execute(
                new ResolveEventMentionCommand(mentionIds.get(0), "orchestration-create-v1", firstIdentities));
        var attached = resolveEventMention.execute(
                new ResolveEventMentionCommand(mentionIds.get(1), "orchestration-attach-v1", secondIdentities));
        var replayed = resolveEventMention.execute(
                new ResolveEventMentionCommand(mentionIds.get(1), "orchestration-attach-v1", secondIdentities));

        assertThat(created.decision().orElseThrow().outcome()).isEqualTo(EventResolutionOutcome.CREATE_NEW);
        assertThat(attached.decision().orElseThrow().outcome()).isEqualTo(EventResolutionOutcome.ATTACH_EXISTING);
        assertThat(attached.persistedResult().orElseThrow().resolvedEventId())
                .isEqualTo(created.persistedResult().orElseThrow().resolvedEventId());
        assertThat(replayed.persistedResult().orElseThrow().replayed()).isTrue();
        var resolvedEventId =
                created.persistedResult().orElseThrow().resolvedEventId().orElseThrow();
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM event_resolution_decisions
                        WHERE outcome = 'ATTACH_EXISTING'
                          AND jsonb_array_length(
                                  candidate_snapshot->'mentionHits'
                              ) = 1
                          AND jsonb_array_length(
                                  candidate_snapshot->'candidateEvents'
                              ) = 1
                          AND jsonb_array_length(
                                  candidate_snapshot->'unassignedHits'
                              ) = 0
                          AND (candidate_snapshot #>>
                                  '{candidateEvents,0,eventId}')::uuid =
                                  :eventId
                          AND (candidate_snapshot #>>
                                  '{candidateEvents,0,supportingMentions,0,mentionId}')::uuid =
                                  :supportingMentionId
                          AND jsonb_array_length(verification_results) = 1
                        """)
                        .param("eventId", resolvedEventId)
                        .param("supportingMentionId", mentionIds.getFirst())
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM event_resolution_decisions
                        WHERE outcome = 'ATTACH_EXISTING'
                          AND reason = 'SINGLE_ADMISSIBLE_CANDIDATE'
                          AND resolution_policy_version =
                              :resolutionPolicyVersion
                          AND verification_results #>> '{0,status}' =
                              'ADMISSIBLE'
                          AND verification_results #>>
                              '{0,typeCheck,result}' = 'PASS'
                          AND verification_results #>>
                              '{0,timeCheck,result}' = 'PASS'
                          AND verification_results #>>
                              '{0,participantCheck,result}' = 'PASS'
                          AND verification_results #>>
                              '{0,locationCheck,result}' = 'PASS'
                          AND resolved_event_id = :eventId
                        """)
                        .param("eventId", resolvedEventId)
                        .param("resolutionPolicyVersion", ResolutionDecisionPolicy.VERSION)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM event_resolution_decisions
                        WHERE outcome = 'CREATE_NEW'
                          AND reason = 'NO_CANDIDATES'
                          AND mention_id = :mentionId
                          AND resolution_policy_version =
                              :resolutionPolicyVersion
                          AND verification_results = '[]'::jsonb
                        """)
                        .param("mentionId", mentionIds.getFirst())
                        .param("resolutionPolicyVersion", ResolutionDecisionPolicy.VERSION)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(jdbcClient
                        .sql("SELECT COUNT(*) FROM events WHERE id = :id")
                        .param("id", resolvedEventId)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*) FROM event_mention_assignments
                        WHERE mention_id IN (:first, :second)
                        """)
                        .param("first", mentionIds.getFirst())
                        .param("second", mentionIds.getLast())
                        .query(Long.class)
                        .single())
                .isEqualTo(2L);
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*) FROM event_resolution_decisions
                        WHERE mention_id IN (:first, :second)
                        """)
                        .param("first", mentionIds.getFirst())
                        .param("second", mentionIds.getLast())
                        .query(Long.class)
                        .single())
                .isEqualTo(2L);
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*) FROM mention_entity_resolution_runs
                        WHERE mention_id IN (:first, :second)
                        """)
                        .param("first", mentionIds.getFirst())
                        .param("second", mentionIds.getLast())
                        .query(Long.class)
                        .single())
                .isEqualTo(2L);
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM mention_entity_resolutions resolution
                        JOIN mention_entity_resolution_runs run ON run.id = resolution.run_id
                        WHERE run.mention_id IN (:first, :second)
                        """)
                        .param("first", mentionIds.getFirst())
                        .param("second", mentionIds.getLast())
                        .query(Long.class)
                        .single())
                .isEqualTo(8L);
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM mention_entity_resolution_candidates candidate
                        JOIN mention_entity_resolutions resolution ON resolution.id = candidate.resolution_id
                        JOIN mention_entity_resolution_runs run ON run.id = resolution.run_id
                        WHERE run.mention_id IN (:first, :second)
                        """)
                        .param("first", mentionIds.getFirst())
                        .param("second", mentionIds.getLast())
                        .query(Long.class)
                        .single())
                .isEqualTo(6L);
        assertThat(jdbcClient
                        .sql("""
                        SELECT resolution.status, COUNT(*)
                        FROM mention_entity_resolutions resolution
                        JOIN mention_entity_resolution_runs run ON run.id = resolution.run_id
                        WHERE run.mention_id IN (:first, :second)
                        GROUP BY resolution.status
                        """)
                        .param("first", mentionIds.getFirst())
                        .param("second", mentionIds.getLast())
                        .query((row, rowNumber) -> Map.entry(row.getString("status"), row.getLong("count")))
                        .list())
                .containsExactlyInAnyOrder(
                        Map.entry("RESOLVED", 4L), Map.entry("AMBIGUOUS", 2L), Map.entry("PROVISIONAL", 2L));
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM mention_entity_resolution_candidates candidate
                        JOIN mention_entity_resolutions resolution ON resolution.id = candidate.resolution_id
                        JOIN mention_entity_resolution_runs run ON run.id = resolution.run_id
                        WHERE candidate.match_kind = 'CONFIRMED_ALIAS'
                          AND run.mention_id IN (:first, :second)
                          AND candidate.confidence = 1.0
                          AND candidate.reason_codes @> '["EXACT_CONFIRMED_ALIAS"]'::jsonb
                        """)
                        .param("first", mentionIds.getFirst())
                        .param("second", mentionIds.getLast())
                        .query(Long.class)
                        .single())
                .isEqualTo(4L);
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM mention_entity_resolution_candidates candidate
                        JOIN mention_entity_resolutions resolution ON resolution.id = candidate.resolution_id
                        JOIN mention_entity_resolution_runs run ON run.id = resolution.run_id
                        WHERE candidate.confidence > 0.8
                          AND candidate.confidence < 1.0
                          AND run.mention_id IN (:first, :second)
                          AND candidate.reason_codes @> '["FUZZY_CANONICAL_NAME"]'::jsonb
                        """)
                        .param("first", mentionIds.getFirst())
                        .param("second", mentionIds.getLast())
                        .query(Long.class)
                        .single())
                .isEqualTo(2L);
        assertThat(jdbcClient
                        .sql("""
                        SELECT membership_version
                        FROM events
                        WHERE id = :id
                        """)
                        .param("id", resolvedEventId)
                        .query(Long.class)
                        .single())
                .isEqualTo(2L);
        var constraints = jdbcClient
                .sql("""
                        SELECT consistency_status,
                               canonical_constraints->>'schemaVersion'
                                   AS schema_version,
                               canonical_constraints->>'aggregationVersion'
                                   AS aggregation_version,
                               CAST(canonical_constraints->>'sourceMentionCount'
                                   AS INTEGER) AS source_mention_count,
                               jsonb_array_length(
                                   canonical_constraints->'conflicts'
                               ) AS conflict_count
                        FROM events
                        WHERE id = :id
                        """)
                .param("id", resolvedEventId)
                .query((row, rowNumber) -> new CanonicalConstraintState(
                        row.getString("consistency_status"),
                        row.getString("schema_version"),
                        row.getString("aggregation_version"),
                        row.getInt("source_mention_count"),
                        row.getInt("conflict_count")))
                .single();
        assertThat(constraints)
                .isEqualTo(new CanonicalConstraintState(
                        "CONSISTENT",
                        CanonicalConstraintAggregator.CONSTRAINTS_SCHEMA_VERSION,
                        CanonicalConstraintAggregator.VERSION,
                        2,
                        0));
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM event_resolution_decisions
                        WHERE mention_id IN (:first, :second)
                          AND source_facts #>>
                                  '{time,normalizationVersion}' =
                                  'event-time-normalization-v2'
                          AND source_facts #>>
                                  '{time,interval,startInclusive}' =
                                  '2026-10-24T00:00:00Z'
                          AND source_facts #>>
                                  '{time,interval,endExclusive}' =
                                  '2026-10-25T00:00:00Z'
                        """)
                        .param("first", mentionIds.getFirst())
                        .param("second", mentionIds.getLast())
                        .query(Long.class)
                        .single())
                .isEqualTo(2L);
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM events
                        WHERE id = :eventId
                          AND canonical_constraints #>>
                                  '{time,normalizationVersion}' =
                                  'event-time-normalization-v2'
                          AND canonical_constraints #>>
                                  '{time,interval,startInclusive}' =
                                  '2026-10-24T00:00:00Z'
                          AND canonical_constraints #>>
                                  '{time,interval,endExclusive}' =
                                  '2026-10-25T00:00:00Z'
                        """)
                        .param("eventId", resolvedEventId)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM event_constraint_snapshots
                        WHERE event_id = :eventId
                          AND canonical_constraints #>>
                                  '{time,normalizationVersion}' =
                                  'event-time-normalization-v2'
                          AND canonical_constraints #>>
                                  '{time,interval,startInclusive}' =
                                  '2026-10-24T00:00:00Z'
                          AND canonical_constraints #>>
                                  '{time,interval,endExclusive}' =
                                  '2026-10-25T00:00:00Z'
                        """)
                        .param("eventId", resolvedEventId)
                        .query(Long.class)
                        .single())
                .isEqualTo(2L);
        assertThat(jdbcClient
                        .sql("""
                        SELECT snapshot_version,
                               membership_version,
                               CAST(canonical_constraints->>
                                   'sourceMentionCount' AS INTEGER)
                                   AS source_mention_count,
                               resolution_decision_id IS NOT NULL
                                   AS has_decision
                        FROM event_constraint_snapshots
                        WHERE event_id = :eventId
                        ORDER BY snapshot_version
                        """)
                        .param("eventId", resolvedEventId)
                        .query((row, rowNumber) -> new ConstraintSnapshotVersion(
                                row.getLong("snapshot_version"),
                                row.getLong("membership_version"),
                                row.getInt("source_mention_count"),
                                row.getBoolean("has_decision")))
                        .list())
                .containsExactly(
                        new ConstraintSnapshotVersion(1, 1, 1, true), new ConstraintSnapshotVersion(2, 2, 2, true));
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM event_constraint_snapshots snapshot
                        JOIN events event ON event.id = snapshot.event_id
                        WHERE snapshot.event_id = :eventId
                          AND snapshot.snapshot_version = 2
                          AND snapshot.canonical_type = event.canonical_type
                          AND snapshot.canonical_constraints =
                              event.canonical_constraints
                          AND snapshot.consistency_status =
                              event.consistency_status
                        """)
                        .param("eventId", resolvedEventId)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        verify(embeddingModel, times(2)).call(ArgumentMatchers.any());
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM event_mention_progression_decisions
                        WHERE mention_id IN (:mentionIds)
                          AND policy_version = :policyVersion
                          AND disposition = 'RESOLVE'
                        """)
                        .param("mentionIds", mentionIds)
                        .param("policyVersion", EventMentionProgressionPolicy.VERSION)
                        .query(Long.class)
                        .single())
                .isEqualTo(2L);
        reprocessor.enqueueStaleMentions();
        assertThat(reprocessingRequests(mentionIds))
                .as("extraction already queued requests for this version")
                .isZero();

        // REL-40: a catalog relation added later reaches the candidate facts of the existing Event.
        var eventId = jdbcClient
                .sql("""
                        SELECT event_id FROM event_mention_assignments WHERE mention_id = :id AND active
                        """)
                .param("id", mentionIds.get(0))
                .query(UUID.class)
                .single();
        var before = candidateFacts(eventId);
        var security = registerCanonicalEntity.execute(new RegisterCanonicalEntityCommand(
                UUID.randomUUID(), CanonicalEntityType.ASSET, "Acme Holdings stock", Set.of()));
        jdbcClient
                .sql("""
                INSERT INTO entity_relations (id, from_entity_id, to_entity_id, relation_type, source)
                VALUES (:id, :from, :to, 'ISSUER_OF', 'TEST')
                """)
                .param("id", UUID.randomUUID())
                .param("from", BUYER_ID)
                .param("to", security)
                .update();
        var after = candidateFacts(eventId);
        var again = candidateFacts(eventId);

        assertThat(before.entities())
                .filteredOn(entity -> entity.entityId().equals(BUYER_ID))
                .allSatisfy(entity -> assertThat(entity.anchorGroupKey()).isNull());
        assertThat(after.entities())
                .filteredOn(entity -> entity.entityId().equals(BUYER_ID))
                .isNotEmpty()
                .allSatisfy(entity -> assertThat(entity.anchorGroupKey()).isNotNull());
        assertThat(after.eventFactsVersion())
                .as("the changed facts get a new version")
                .isGreaterThan(before.eventFactsVersion());
        assertThat(again.eventFactsVersion())
                .as("reading again without a change is idempotent")
                .isEqualTo(after.eventFactsVersion());
    }

    @Test
    @DirtiesContext(methodMode = DirtiesContext.MethodMode.AFTER_METHOD)
    void randomizedNamesShiftedDatesAndAnUnseenDomainFollowTheSameResolutionLifecycle() {
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        var variants = List.of(
                new LifecycleVariant("Zephyr Biolab " + suffix, "Cobalt Reef Registry " + suffix, "2027-02-11"),
                new LifecycleVariant("Lumen Cooperative " + suffix, "Pelagic Sensor Guild " + suffix, "2031-07-19"),
                new LifecycleVariant("Aurora Materials " + suffix, "Tidal Archive " + suffix, "2040-12-03"));

        for (var variant : variants) {
            var articleId = UUID.randomUUID();
            var text = variant.buyer() + " acquired " + variant.target() + " in the unseen cobalt ecology domain on "
                    + variant.date() + ".";
            saveArticle(articleId, text, OffsetDateTime.parse(variant.date() + "T08:00:00Z"));
            var runId = extractionStore.save(UUID.randomUUID(), lifecycleExtraction(articleId, variant, text));
            var mentionIds =
                    jdbcClient.sql("""
                            SELECT id FROM event_mentions
                            WHERE extraction_run_id = :runId ORDER BY mention_index
                            """).param("runId", runId).query(UUID.class).list();
            registerCanonicalEntity.execute(new RegisterCanonicalEntityCommand(
                    UUID.randomUUID(), CanonicalEntityType.ORGANIZATION, variant.buyer(), Set.of()));
            registerCanonicalEntity.execute(new RegisterCanonicalEntityCommand(
                    UUID.randomUUID(), CanonicalEntityType.ORGANIZATION, variant.target(), Set.of()));
            var firstFacts = identityFactsProvider.findForMention(mentionIds.getFirst());
            var secondFacts = identityFactsProvider.findForMention(mentionIds.getLast());

            var created = resolveEventMention.execute(
                    new ResolveEventMentionCommand(mentionIds.getFirst(), "metamorphic-lifecycle-v1", firstFacts));
            var attached = resolveEventMention.execute(
                    new ResolveEventMentionCommand(mentionIds.getLast(), "metamorphic-lifecycle-v1", secondFacts));
            var replayed = resolveEventMention.execute(
                    new ResolveEventMentionCommand(mentionIds.getLast(), "metamorphic-lifecycle-v1", secondFacts));

            assertThat(created.decision().orElseThrow().outcome())
                    .as(variant.toString())
                    .isEqualTo(EventResolutionOutcome.CREATE_NEW);
            assertThat(attached.decision().orElseThrow().outcome())
                    .as(variant.toString())
                    .isEqualTo(EventResolutionOutcome.ATTACH_EXISTING);
            assertThat(attached.persistedResult().orElseThrow().resolvedEventId())
                    .as(variant.toString())
                    .isEqualTo(created.persistedResult().orElseThrow().resolvedEventId());
            assertThat(replayed.persistedResult().orElseThrow().replayed())
                    .as(variant.toString())
                    .isTrue();
        }
    }

    @Test
    void openTypeCreatesAnIdentityConfirmedEventThenTheSameMentionFollowsTheTypedRoute() {
        registerCanonicalEntity.execute(
                new RegisterCanonicalEntityCommand(new UUID(0, 104), CanonicalEntityType.ASSET, "Open Fund", Set.of()));
        var articleId = UUID.randomUUID();
        saveArticle(articleId);
        var runId = extractionStore.save(UUID.randomUUID(), openExtractionResult(articleId));
        var mentionId = jdbcClient
                .sql("SELECT id FROM event_mentions WHERE extraction_run_id = :runId")
                .param("runId", runId)
                .query(UUID.class)
                .single();
        var identities = identityFactsProvider.findForMention(mentionId);

        var open =
                resolveEventMention.execute(new ResolveEventMentionCommand(mentionId, "open-type-it-v1", identities));
        var openEventId = open.persistedResult().orElseThrow().resolvedEventId().orElseThrow();

        assertThat(open.decision().orElseThrow().outcome()).isEqualTo(EventResolutionOutcome.CREATE_NEW);
        assertThat(open.decision().orElseThrow().reason())
                .isEqualTo(ResolutionDecisionReason.FIRST_SEEN_UNKNOWN_CLASSIFICATION);
        assertThat(jdbcClient
                        .sql("""
                        SELECT canonical_type IS NULL
                               AND raw_type_label = 'NET_OUTFLOW'
                               AND classification_state = 'UNCLASSIFIED'
                               AND identity_status = 'CONFIRMED'
                        FROM events WHERE id = :id
                        """)
                        .param("id", openEventId)
                        .query(Boolean.class)
                        .single())
                .isTrue();
        assertThat(jdbcClient
                        .sql("""
                        SELECT payload #>> '{facts,rawTypeLabel}'
                        FROM outbox_events
                        WHERE aggregate_id = :id AND event_type = 'canonical-event.changed.v2'
                        """)
                        .param("id", openEventId)
                        .query(String.class)
                        .single())
                .isEqualTo("NET_OUTFLOW");
        assertThat(factsBootstrapReader.readAfter(null, 250).items())
                .filteredOn(facts -> facts.eventId().equals(openEventId))
                .singleElement()
                .satisfies(facts -> {
                    assertThat(facts.eventType()).isNull();
                    assertThat(facts.rawTypeLabel()).isEqualTo("NET_OUTFLOW");
                    assertThat(facts.classificationState()).isEqualTo("UNCLASSIFIED");
                    assertThat(facts.classificationVersion()).isEqualTo(1);
                    assertThat(facts.identityStatus()).isEqualTo(CanonicalEventFacts.IdentityStatus.CONFIRMED);
                });

        assertThat(classificationStore.classify(new EventMentionClassification(
                        mentionId, EventType.FUND_FLOW, "ONTOLOGY_REVIEWED", "event-type-policy-v2")))
                .isEqualTo(EventMentionClassificationStore.Result.APPLIED);
        var mapped =
                resolveEventMention.execute(new ResolveEventMentionCommand(mentionId, "open-type-it-v1", identities));
        var mappedEventId =
                mapped.persistedResult().orElseThrow().resolvedEventId().orElseThrow();

        assertThat(mappedEventId).isNotEqualTo(openEventId);
        assertThat(jdbcClient
                        .sql("SELECT event_type FROM event_mentions WHERE id = :id")
                        .param("id", mentionId)
                        .query(String.class)
                        .single())
                .isEqualTo("FUND_FLOW");
        assertThat(jdbcClient
                        .sql("SELECT canonical_type FROM events WHERE id = :id")
                        .param("id", mappedEventId)
                        .query(String.class)
                        .single())
                .isEqualTo("FUND_FLOW");
        assertThat(jdbcClient.sql("""
                        SELECT event_id FROM event_mention_assignments
                        WHERE mention_id = :id AND active
                        """).param("id", mentionId).query(UUID.class).single())
                .isEqualTo(mappedEventId);
        assertThat(jdbcClient.sql("""
                        SELECT count(*) FROM event_resolution_decisions WHERE mention_id = :id
                        """).param("id", mentionId).query(Long.class).single())
                .isEqualTo(2L);
    }

    @Test
    void contentGroundedOpenTypeCreatesAProvisionalEventWithoutResolvedTimeOrEntities() {
        var articleId = UUID.randomUUID();
        var text = "Saudi Arabia will cut crude production.";
        saveArticle(articleId, text, OffsetDateTime.parse("2026-10-24T08:00:00Z"));
        var runId = extractionStore.save(UUID.randomUUID(), contentGroundedOpenExtractionResult(articleId, text));
        var mentionId = jdbcClient
                .sql("SELECT id FROM event_mentions WHERE extraction_run_id = :runId")
                .param("runId", runId)
                .query(UUID.class)
                .single();

        var result = resolveEventMention.execute(new ResolveEventMentionCommand(
                mentionId, "content-grounded-open-it-v1", identityFactsProvider.findForMention(mentionId)));
        var eventId = result.persistedResult().orElseThrow().resolvedEventId().orElseThrow();

        assertThat(result.decision().orElseThrow().outcome()).isEqualTo(EventResolutionOutcome.CREATE_NEW);
        assertThat(result.decision().orElseThrow().reason())
                .isEqualTo(ResolutionDecisionReason.FIRST_SEEN_UNKNOWN_CLASSIFICATION);
        assertThat(jdbcClient.sql("""
                        SELECT canonical_type IS NULL
                               AND raw_type_label = 'CRUDE_PRODUCTION_CUT'
                               AND classification_state = 'UNCLASSIFIED'
                               AND identity_status = 'PROVISIONAL'
                        FROM events WHERE id = :id
                        """).param("id", eventId).query(Boolean.class).single())
                .isTrue();
    }

    @Test
    void reconcilesPreviouslySplitUnclassifiedParaphrasesAndLeavesNoStaleMembership() {
        var firstArticle = UUID.randomUUID();
        var firstText = "Available vessel space fell sharply.";
        saveArticle(firstArticle, firstText, OffsetDateTime.parse("2026-11-06T14:00:00Z"));
        var firstRun = extractionStore.save(
                UUID.randomUUID(), openStateExtractionResult(firstArticle, firstText, "VESSEL_SPACE_DECLINE"));
        var firstMention = mentionOf(firstRun);
        var first = resolveEventMention.execute(new ResolveEventMentionCommand(
                firstMention, "open-reconciliation-it-v1", identityFactsProvider.findForMention(firstMention)));
        var firstEvent = first.persistedResult().orElseThrow().resolvedEventId().orElseThrow();

        var secondArticle = UUID.randomUUID();
        var secondText = "Available vessel space was at its lowest level in eight months.";
        saveArticle(secondArticle, secondText, OffsetDateTime.parse("2026-11-09T11:00:00Z"));
        var secondRun = extractionStore.save(
                UUID.randomUUID(),
                openStateExtractionResult(secondArticle, secondText, "LOWEST_AVAILABLE_VESSEL_SPACE"));
        var secondMention = mentionOf(secondRun);
        try {
            Mockito.doAnswer(invocation -> embeddingResponse(new float[] {0.0F, 1.0F, 0.0F}))
                    .when(embeddingModel)
                    .call(ArgumentMatchers.any());
            var second = resolveEventMention.execute(new ResolveEventMentionCommand(
                    secondMention, "open-reconciliation-it-v1", identityFactsProvider.findForMention(secondMention)));
            var secondEvent =
                    second.persistedResult().orElseThrow().resolvedEventId().orElseThrow();
            assertThat(secondEvent).isNotEqualTo(firstEvent);
            assertThat(provisionalEvents.provisionalMembers(firstEvent, 5)).containsExactly(firstMention);

            jdbcClient.sql("""
                    UPDATE event_mention_embeddings
                    SET embedding = CAST('{1,0,0}' AS REAL[])
                    WHERE mention_id = :mentionId
                    """).param("mentionId", secondMention).update();
            Mockito.doAnswer(invocation -> embeddingResponse())
                    .when(embeddingModel)
                    .call(ArgumentMatchers.any());

            var reconciler = new ReconcileProvisionalEvents(
                    resolveEventMention, provisionalEvents, identityFactsProvider, relationLinks);
            assertThat(reconciler.afterResolution(secondMention, "open-reconciliation-it-v1", UUID.randomUUID()))
                    .isEqualTo(1);

            assertThat(activeEventOf(firstMention)).isEqualTo(secondEvent);
            assertThat(activeEventOf(secondMention)).isEqualTo(secondEvent);
            assertThat(jdbcClient
                            .sql("""
                    SELECT count(*) FROM event_mention_assignments
                    WHERE event_id = :eventId AND active
                    """)
                            .param("eventId", firstEvent)
                            .query(Long.class)
                            .single())
                    .isZero();
            assertThat(jdbcClient
                            .sql("""
                    SELECT count(DISTINCT event_id) FROM event_mention_assignments
                    WHERE mention_id IN (:mentions) AND active
                    """)
                            .param("mentions", List.of(firstMention, secondMention))
                            .query(Long.class)
                            .single())
                    .isEqualTo(1L);
        } finally {
            Mockito.doAnswer(invocation -> embeddingResponse())
                    .when(embeddingModel)
                    .call(ArgumentMatchers.any());
            Mockito.clearInvocations(embeddingModel);
        }
    }

    private CanonicalEventFacts candidateFacts(UUID eventId) {
        String cursor = null;
        do {
            var page = factsBootstrapReader.readAfter(cursor, 250);
            for (var facts : page.items()) {
                if (facts.eventId().equals(eventId)) return facts;
            }
            cursor = page.nextCursor();
        } while (cursor != null);
        throw new AssertionError("no candidate facts for " + eventId);
    }

    @Test
    void reprocessesPlannedMentionsAndKeepsRetainedMentionsOut() {
        var articleId = UUID.randomUUID();
        saveArticle(articleId);
        var runId = extractionStore.save(
                UUID.randomUUID(), extractionResult(articleId, EventModality.PLANNED, EventModality.POSSIBLE));
        var mentionIds =
                jdbcClient.sql("""
                        SELECT id
                        FROM event_mentions
                        WHERE extraction_run_id = :runId
                        ORDER BY mention_index
                        """).param("runId", runId).query(UUID.class).list();
        var plannedId = mentionIds.get(0);
        var possibleId = mentionIds.get(1);
        // Simulate requests published and retained under progression v1.
        jdbcClient.sql("""
                        UPDATE outbox_events
                        SET payload = jsonb_set(
                                payload,
                                '{processingVersion}',
                                '"resolution-processing-before-v2"'
                            )
                        WHERE correlation_id = :runId
                        """).param("runId", runId).update();
        saveProgression(plannedId, "event-mention-progression-v1");
        var noIdentities = new ConfirmedIdentityFacts("identity-resolution-v1", Map.of(), Set.of());

        var retained = resolveEventMention.execute(
                new ResolveEventMentionCommand(possibleId, "retained-resolution-v1", noIdentities));
        resolveEventMention.execute(new ResolveEventMentionCommand(possibleId, "retained-resolution-v1", noIdentities));
        reprocessor.enqueueStaleMentions();
        reprocessor.enqueueStaleMentions();

        assertThat(retained.progression().disposition()).isEqualTo(MentionDisposition.RETAIN_ONLY);
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM event_mention_progression_decisions
                        WHERE mention_id = :mentionId
                        """)
                        .param("mentionId", possibleId)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(reprocessingRequests(List.of(plannedId))).isEqualTo(1L);
        assertThat(reprocessingRequests(List.of(possibleId))).isZero();
        assertThat(jdbcClient
                        .sql("""
                        SELECT COUNT(*)
                        FROM event_resolution_decisions
                        WHERE mention_id = :mentionId
                        """)
                        .param("mentionId", possibleId)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    @Test
    void recordsRetainOnlyProgressionForDeniedMention() {
        var articleId = UUID.randomUUID();
        saveArticle(articleId);
        var runId = extractionStore.save(
                UUID.randomUUID(), extractionResult(articleId, EventModality.DENIED, EventModality.OCCURRED));
        var deniedId =
                jdbcClient.sql("""
                        SELECT id
                        FROM event_mentions
                        WHERE extraction_run_id = :runId
                          AND mention_index = 0
                        """).param("runId", runId).query(UUID.class).single();

        var retained = resolveEventMention.execute(new ResolveEventMentionCommand(
                deniedId,
                "retained-resolution-v1",
                new ConfirmedIdentityFacts("identity-resolution-v1", Map.of(), Set.of())));

        assertThat(retained.progression().disposition()).isEqualTo(MentionDisposition.RETAIN_ONLY);
        assertThat(jdbcClient
                        .sql("""
                        SELECT disposition
                        FROM event_mention_progression_decisions
                        WHERE mention_id = :mentionId
                          AND policy_version = :policyVersion
                        """)
                        .param("mentionId", deniedId)
                        .param("policyVersion", EventMentionProgressionPolicy.VERSION)
                        .query(String.class)
                        .single())
                .isEqualTo("RETAIN_ONLY");
        assertThat(jdbcClient
                        .sql("""
                        SELECT (SELECT COUNT(*) FROM event_resolution_decisions
                                WHERE mention_id = :mentionId)
                             + (SELECT COUNT(*) FROM event_mention_assignments
                                WHERE mention_id = :mentionId)
                        """)
                        .param("mentionId", deniedId)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    @Test
    void retainOnlyPropositionEndpointsKeepOnePendingBindingWithoutAssignments() {
        var articleId = UUID.randomUUID();
        saveArticle(articleId);
        var contentHash = "c".repeat(64);
        var claim = new RelationClaim(
                0,
                1,
                null,
                null,
                RelationClaim.Attribution.AUTHOR,
                null,
                false,
                false,
                null,
                List.of(new RelationClaim.Evidence("P001", "acquired")),
                RelationClaim.PROPOSITION_CONTRACT,
                true,
                RelationClaim.Polarity.SUPPORTS,
                RelationClaim.EXTRACTOR_CONTRACT_V2);
        var result = new ExtractionResult(
                articleId,
                contentHash,
                "segmenter-v1",
                "extractor-v1",
                "prompt-v1",
                "schema-v1",
                "test-model",
                List.of(),
                List.of(
                        mention(articleId, contentHash, EventModality.POSSIBLE),
                        mention(articleId, contentHash, EventModality.POSSIBLE)),
                RequiredRoleRepairDiagnostics.notRequired("repair-v1"),
                List.of(),
                List.of(claim),
                List.of());
        var runId = extractionStore.save(UUID.randomUUID(), result);
        var mentionIds =
                jdbcClient.sql("""
                        SELECT id FROM event_mentions WHERE extraction_run_id = :runId ORDER BY mention_index
                        """).param("runId", runId).query(UUID.class).list();
        var facts = new ConfirmedIdentityFacts("identity-resolution-v1", Map.of(), Set.of());

        assertThat(resolveEventMention
                        .execute(new ResolveEventMentionCommand(mentionIds.get(0), "retained-proposition-v1", facts))
                        .progression()
                        .disposition())
                .isEqualTo(MentionDisposition.RETAIN_ONLY);
        assertThat(resolveEventMention
                        .execute(new ResolveEventMentionCommand(mentionIds.get(1), "retained-proposition-v1", facts))
                        .progression()
                        .disposition())
                .isEqualTo(MentionDisposition.RETAIN_ONLY);

        assertThat(jdbcClient.sql("""
                        SELECT binding.state
                        FROM event_relation_proposition_binding_versions binding
                        JOIN event_relation_claims claim ON claim.id = binding.proposition_id
                        WHERE claim.extraction_run_id = :runId AND binding.current
                        """).param("runId", runId).query(String.class).single())
                .isEqualTo("PENDING");
        assertThat(jdbcClient.sql("""
                        SELECT count(*) FROM event_relation_proposition_binding_versions binding
                        JOIN event_relation_claims claim ON claim.id = binding.proposition_id
                        WHERE claim.extraction_run_id = :runId
                        """).param("runId", runId).query(Long.class).single())
                .isEqualTo(1);
        assertThat(jdbcClient
                        .sql("""
                        SELECT count(*) FROM event_mention_assignment_versions assignment
                        WHERE assignment.mention_id IN (:mentionIds)
                        """)
                        .param("mentionIds", mentionIds)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    private long reprocessingRequests(List<UUID> mentionIds) {
        return jdbcClient
                .sql("""
                        SELECT COUNT(*)
                        FROM outbox_events
                        WHERE event_type LIKE
                              'event-mention.reprocessing-requested.%'
                          AND aggregate_id IN (:mentionIds)
                        """)
                .param("mentionIds", mentionIds)
                .query(Long.class)
                .single();
    }

    private void saveProgression(UUID mentionId, String policyVersion) {
        jdbcClient
                .sql("""
                        INSERT INTO event_mention_progression_decisions (
                            id, mention_id, policy_version, disposition, reason
                        )
                        VALUES (
                            :id, :mentionId, :policyVersion, 'RETAIN_ONLY',
                            'Source presents the event as planned'
                        )
                        """)
                .param("id", UUID.randomUUID())
                .param("mentionId", mentionId)
                .param("policyVersion", policyVersion)
                .update();
    }

    private record CanonicalConstraintState(
            String consistencyStatus,
            String schemaVersion,
            String aggregationVersion,
            int sourceMentionCount,
            int conflictCount) {}

    private record ConstraintSnapshotVersion(
            long snapshotVersion, long membershipVersion, int sourceMentionCount, boolean hasDecision) {}

    @Test
    void aTransientRetrievalFailureRetriesAndCreatesOnePendingBinding() {
        var articleId = UUID.randomUUID();
        saveArticle(articleId);
        var runId = extractionStore.save(UUID.randomUUID(), extractionWithUnresolvedCause(articleId));
        var mentionIds =
                jdbcClient.sql("""
                        SELECT id FROM event_mentions
                        WHERE extraction_run_id = :runId
                        ORDER BY mention_index
                        """).param("runId", runId).query(UUID.class).list();
        var causeId = mentionIds.get(0);
        var effectId = mentionIds.get(1);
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
                .param("runId", runId)
                .param("cause", causeId)
                .param("effect", effectId)
                .update();
        registerCanonicalEntities();
        var calls = new AtomicInteger();
        try {
            Mockito.doAnswer(invocation -> {
                        if (calls.getAndIncrement() == 1) {
                            throw new IllegalStateException("embedding down");
                        }
                        return embeddingResponse();
                    })
                    .when(embeddingModel)
                    .call(ArgumentMatchers.any());
            resolveEventMention.execute(new ResolveEventMentionCommand(
                    effectId, "retrieval-retry-v1", identityFactsProvider.findForMention(effectId)));
            var failed = resolveEventMention.execute(new ResolveEventMentionCommand(
                    causeId, "retrieval-retry-v1", identityFactsProvider.findForMention(causeId)));

            assertThat(failed.decision().orElseThrow().reason())
                    .isEqualTo(ResolutionDecisionReason.RETRIEVAL_UNAVAILABLE);
            assertThat(jdbcClient
                            .sql("""
                            SELECT reason FROM event_resolution_decisions WHERE mention_id = :id
                            """)
                            .param("id", causeId)
                            .query(String.class)
                            .single())
                    .isEqualTo("RETRIEVAL_UNAVAILABLE");
            assertThat(jdbcClient
                            .sql("""
                            SELECT candidate_snapshot IS NULL FROM event_resolution_decisions WHERE mention_id = :id
                            """)
                            .param("id", causeId)
                            .query(Boolean.class)
                            .single())
                    .isTrue();
            assertThat(jdbcClient
                            .sql("""
                            SELECT status FROM event_resolution_retrieval_retries WHERE mention_id = :id
                            """)
                            .param("id", causeId)
                            .query(String.class)
                            .single())
                    .isEqualTo("PENDING");
            assertThat(jdbcClient
                            .sql("""
                            SELECT COUNT(*) FROM event_mention_assignments WHERE mention_id = :id AND active
                            """)
                            .param("id", causeId)
                            .query(Long.class)
                            .single())
                    .isZero();
            jdbcClient.sql("""
                            UPDATE event_resolution_retrieval_retries
                            SET next_attempt_at = CURRENT_TIMESTAMP - INTERVAL '1 minute'
                            WHERE mention_id = :id
                            """).param("id", causeId).update();
            reprocessor.enqueueStaleMentions();
            assertThat(jdbcClient
                            .sql("""
                            SELECT COUNT(*) FROM outbox_events
                            WHERE aggregate_id = :id AND event_type LIKE 'event-mention.reprocessing-requested.%'
                            """)
                            .param("id", causeId)
                            .query(Long.class)
                            .single())
                    .isEqualTo(1L);

            var recovered = resolveEventMention.execute(new ResolveEventMentionCommand(
                    causeId, "retrieval-retry-v1", identityFactsProvider.findForMention(causeId)));

            assertThat(recovered.decision().orElseThrow().reason())
                    .isEqualTo(ResolutionDecisionReason.MISSING_REQUIRED_IDENTITIES);
            assertThat(recovered.persistedResult().orElseThrow().replayed()).isFalse();
            assertThat(jdbcClient
                            .sql("""
                            SELECT COUNT(*) FROM event_resolution_decisions WHERE mention_id = :id
                            """)
                            .param("id", causeId)
                            .query(Long.class)
                            .single())
                    .isEqualTo(1L);
            assertThat(jdbcClient
                            .sql("""
                            SELECT reason, candidate_snapshot IS NOT NULL
                            FROM event_resolution_decisions WHERE mention_id = :id
                            """)
                            .param("id", causeId)
                            .query((row, number) -> row.getString("reason") + ":" + row.getBoolean(2))
                            .single())
                    .isEqualTo("MISSING_REQUIRED_IDENTITIES:true");
            assertThat(jdbcClient
                            .sql("""
                            SELECT status FROM event_resolution_retrieval_retries WHERE mention_id = :id
                            """)
                            .param("id", causeId)
                            .query(String.class)
                            .single())
                    .isEqualTo("RESOLVED");
            assertThat(jdbcClient
                            .sql("""
                            SELECT COUNT(*) FROM event_mention_assignments WHERE mention_id = :id AND active
                            """)
                            .param("id", causeId)
                            .query(Long.class)
                            .single())
                    .isZero();
            assertThat(jdbcClient
                            .sql("""
                            SELECT COUNT(*) FROM event_relation_proposition_pending WHERE proposition_id = :id
                            """)
                            .param("id", claimId)
                            .query(Long.class)
                            .single())
                    .isEqualTo(1L);
            assertThat(jdbcClient
                            .sql("""
                            SELECT COUNT(*) FROM outbox_events
                            WHERE event_type = 'event-relation-proposition-pending.changed'
                              AND payload::text LIKE :claim
                            """)
                            .param("claim", "%" + claimId + "%")
                            .query(Long.class)
                            .single())
                    .isEqualTo(1L);
            assertThat(jdbcClient
                            .sql("""
                            SELECT (payload->'source'->>'kind') || ':'
                                || COALESCE((payload->'source'->>'eventId'), '-') || '->'
                                || (payload->'target'->>'kind')
                            FROM outbox_events
                            WHERE event_type = 'open-causal-proposition.changed'
                              AND payload->>'propositionId' = :claim
                            """)
                            .param("claim", claimId.toString())
                            .query(String.class)
                            .single())
                    .isEqualTo("MENTION:-->EVENT");
            var openPayload = jdbcClient
                    .sql("""
                    SELECT payload::text FROM outbox_events
                    WHERE event_type='open-causal-proposition.changed' AND payload->>'propositionId'=:claim
                    ORDER BY created_at DESC LIMIT 1
                    """)
                    .param("claim", claimId.toString())
                    .query(String.class)
                    .single();
            openCandidates.apply(objectMapper.readValue(openPayload, OpenCausalPropositionChanged.class));
            var candidatePayload = jdbcClient
                    .sql("""
                    SELECT payload::text FROM outbox_events
                    WHERE event_type=:type AND payload->>'propositionId'=:claim
                    ORDER BY created_at DESC LIMIT 1
                    """)
                    .param("type", CandidateOpenHypothesisChanged.EVENT_TYPE)
                    .param("claim", claimId.toString())
                    .query(String.class)
                    .single();
            var candidate = objectMapper.readValue(candidatePayload, CandidateOpenHypothesisChanged.class);
            openIntake.apply(candidate);
            openHydration.runOnce();
            Awaitility.await()
                    .atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThat(jdbcClient
                                    .sql("""
                            SELECT processing_state FROM causal_open_candidate_intake WHERE candidate_id=:id
                            """)
                                    .param("id", candidate.candidateId())
                                    .query(String.class)
                                    .single())
                            .isEqualTo("REGISTERED"));
            assertThat(jdbcClient
                            .sql("""
                    SELECT count(*) FROM causal_open_hypothesis_work
                    WHERE hypothesis_id=:id AND action='ANALYZE' AND status='READY'
                    """)
                            .param("id", candidate.candidateId())
                            .query(Long.class)
                            .single())
                    .isEqualTo(1L);
            assertThat(jdbcClient
                            .sql("""
                            SELECT COUNT(*) FROM event_relation_claim_links
                            WHERE claim_ids::text LIKE :claim
                            """)
                            .param("claim", "%" + claimId + "%")
                            .query(Long.class)
                            .single())
                    .isZero();
        } finally {
            Mockito.doAnswer(invocation -> embeddingResponse())
                    .when(embeddingModel)
                    .call(ArgumentMatchers.any());
            Mockito.clearInvocations(embeddingModel);
        }
    }

    @Test
    void aPublishedRetryDoesNotBlockTheNextAttemptOrExhaustion() {
        var articleId = UUID.randomUUID();
        saveArticle(articleId);
        var runId = extractionStore.save(UUID.randomUUID(), extractionWithUnresolvedCause(articleId));
        var causeId =
                jdbcClient.sql("""
                        SELECT id FROM event_mentions
                        WHERE extraction_run_id = :runId
                        ORDER BY mention_index
                        LIMIT 1
                        """).param("runId", runId).query(UUID.class).single();
        try {
            Mockito.doThrow(new IllegalStateException("embedding down"))
                    .when(embeddingModel)
                    .call(ArgumentMatchers.any());
            for (var attempt = 1; attempt <= 2; attempt++) {
                var failed = resolveEventMention.execute(new ResolveEventMentionCommand(
                        causeId, "retrieval-retry-v1", identityFactsProvider.findForMention(causeId)));
                assertThat(failed.decision().orElseThrow().reason())
                        .isEqualTo(ResolutionDecisionReason.RETRIEVAL_UNAVAILABLE);
                jdbcClient.sql("""
                                UPDATE event_resolution_retrieval_retries
                                SET next_attempt_at = CURRENT_TIMESTAMP - INTERVAL '1 minute'
                                WHERE mention_id = :id
                                """).param("id", causeId).update();
                reprocessor.enqueueStaleMentions();
                jdbcClient.sql("""
                                UPDATE outbox_events
                                SET status = 'PUBLISHED',
                                    published_at = CURRENT_TIMESTAMP
                                WHERE aggregate_id = :id
                                  AND event_type LIKE 'event-mention.reprocessing-requested.%'
                                  AND status = 'PENDING'
                                """).param("id", causeId).update();
            }

            var types =
                    jdbcClient.sql("""
                            SELECT event_type FROM outbox_events
                            WHERE aggregate_id = :id
                              AND event_type LIKE 'event-mention.reprocessing-requested.%'
                            ORDER BY event_type
                            """).param("id", causeId).query(String.class).list();
            assertThat(types).hasSize(2);
            assertThat(types.get(0)).endsWith(".1");
            assertThat(types.get(1)).endsWith(".2");

            var exhausted = resolveEventMention.execute(new ResolveEventMentionCommand(
                    causeId, "retrieval-retry-v1", identityFactsProvider.findForMention(causeId)));
            assertThat(exhausted.decision().orElseThrow().reason())
                    .isEqualTo(ResolutionDecisionReason.RETRIEVAL_EXHAUSTED);
            jdbcClient.sql("""
                            UPDATE event_resolution_retrieval_retries
                            SET next_attempt_at = CURRENT_TIMESTAMP - INTERVAL '1 minute'
                            WHERE mention_id = :id
                            """).param("id", causeId).update();
            reprocessor.enqueueStaleMentions();

            assertThat(jdbcClient
                            .sql("""
                            SELECT status, attempt_count FROM event_resolution_retrieval_retries
                            WHERE mention_id = :id
                            """)
                            .param("id", causeId)
                            .query((row, number) -> row.getString("status") + ":" + row.getInt("attempt_count"))
                            .single())
                    .isEqualTo("EXHAUSTED:3");
            assertThat(jdbcClient
                            .sql("""
                            SELECT COUNT(*) FROM outbox_events
                            WHERE aggregate_id = :id
                              AND event_type LIKE 'event-mention.reprocessing-requested.%'
                            """)
                            .param("id", causeId)
                            .query(Long.class)
                            .single())
                    .isEqualTo(2L);
            assertThat(jdbcClient
                            .sql("""
                            SELECT COUNT(*) FROM event_resolution_decisions WHERE mention_id = :id
                            """)
                            .param("id", causeId)
                            .query(Long.class)
                            .single())
                    .isEqualTo(1L);
            assertThat(jdbcClient
                            .sql("""
                            SELECT reason FROM event_resolution_decisions WHERE mention_id = :id
                            """)
                            .param("id", causeId)
                            .query(String.class)
                            .single())
                    .isEqualTo("RETRIEVAL_EXHAUSTED");
            assertThat(jdbcClient
                            .sql("""
                            SELECT COUNT(*) FROM event_mention_assignments WHERE mention_id = :id AND active
                            """)
                            .param("id", causeId)
                            .query(Long.class)
                            .single())
                    .isZero();
        } finally {
            Mockito.doAnswer(invocation -> embeddingResponse())
                    .when(embeddingModel)
                    .call(ArgumentMatchers.any());
            Mockito.clearInvocations(embeddingModel);
        }
    }

    private void saveArticle(UUID articleId) {
        saveArticle(articleId, evidenceText(), OffsetDateTime.parse("2026-10-24T08:00:00Z"));
    }

    private void saveArticle(UUID articleId, String content, OffsetDateTime publishedAt) {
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
                            'ResolveEventMention test',
                            :content,
                            :contentFingerprint,
                            'en',
                            :publishedAt,
                            'PROCESSING'
                        )
                        """)
                .param("id", articleId)
                .param("articleKey", hash(articleId, 'a'))
                .param("canonicalUrl", "https://resolution.test/" + articleId)
                .param("content", content)
                .param("contentFingerprint", hash(articleId, 'b'))
                .param("publishedAt", publishedAt)
                .update();
    }

    private static ExtractionResult lifecycleExtraction(UUID articleId, LifecycleVariant variant, String text) {
        var contentHash = hash(articleId, 'c');
        var evidence = new EvidenceReference(articleId, contentHash, 0, text.length(), text);
        var statement = variant.buyer() + " acquired " + variant.target() + ".";
        var mention = new EventMention(
                articleId,
                contentHash,
                EventType.ACQUISITION,
                statement,
                EventModality.OCCURRED,
                new EventTrigger("acquired", evidence),
                List.of(
                        new EventArgument(EventArgumentRole.BUYER, variant.buyer(), evidence),
                        new EventArgument(EventArgumentRole.TARGET, variant.target(), evidence)),
                new MentionedTime(
                        variant.date(), EventTimeKind.EXACT, TimeGranularity.DAY, variant.date(), null, evidence),
                List.of(evidence));
        return new ExtractionResult(
                articleId,
                contentHash,
                "segmenter-v1",
                "extractor-v11",
                "prompt-v11",
                "event-extraction-response-v8-open-mentions-v1",
                "test-model",
                List.of(),
                List.of(mention, mention),
                RequiredRoleRepairDiagnostics.notRequired("repair-v1"));
    }

    private static ExtractionResult extractionWithUnresolvedCause(UUID articleId) {
        var contentHash = "c".repeat(64);
        return new ExtractionResult(
                articleId,
                contentHash,
                "segmenter-v1",
                "extractor-v1",
                "prompt-v1",
                "schema-v1",
                "test-model",
                List.of(),
                List.of(
                        unresolvedCause(articleId, contentHash),
                        mention(articleId, contentHash, EventModality.OCCURRED)),
                RequiredRoleRepairDiagnostics.notRequired("repair-v1"));
    }

    private static EventMention unresolvedCause(UUID articleId, String contentHash) {
        var evidence =
                new EvidenceReference(articleId, contentHash, 0, evidenceText().length(), evidenceText());
        return new EventMention(
                articleId,
                contentHash,
                EventType.ACQUISITION,
                "Acme acquired Beta.",
                EventModality.OCCURRED,
                new EventTrigger("acquired", evidence),
                List.of(),
                MentionedTime.unknown(),
                List.of(evidence));
    }

    private static EmbeddingResponse embeddingResponse() {
        return embeddingResponse(new float[] {1.0F, 0.0F, 0.0F});
    }

    private static EmbeddingResponse embeddingResponse(float[] vector) {
        return new EmbeddingResponse(
                List.of(new Embedding(vector, 0)),
                new EmbeddingResponseMetadata("test-embedding-model", new DefaultUsage(5, 0)));
    }

    private static ExtractionResult extractionResult(UUID articleId) {
        return extractionResult(articleId, EventModality.OCCURRED, EventModality.OCCURRED);
    }

    private static ExtractionResult openExtractionResult(UUID articleId) {
        var contentHash = "c".repeat(64);
        var evidenceText = "Open Fund recorded a net outflow on 2026-10-24.";
        var evidence = new EvidenceReference(articleId, contentHash, 0, evidenceText.length(), evidenceText);
        var mention = new EventMention(
                articleId,
                contentHash,
                null,
                "Open Fund recorded a net outflow.",
                EventModality.OCCURRED,
                new EventTrigger("recorded", evidence),
                List.of(new EventArgument(EventArgumentRole.ASSET, "Open Fund", evidence)),
                new MentionedTime("2026-10-24", EventTimeKind.EXACT, TimeGranularity.DAY, "2026-10-24", null, evidence),
                List.of(evidence),
                "NET_OUTFLOW");
        return new ExtractionResult(
                articleId,
                contentHash,
                "segmenter-v1",
                "extractor-v11",
                "prompt-v11",
                "event-extraction-response-v8-open-mentions-v1",
                "test-model",
                List.of(),
                List.of(mention),
                RequiredRoleRepairDiagnostics.notRequired("repair-v1"));
    }

    private static ExtractionResult contentGroundedOpenExtractionResult(UUID articleId, String text) {
        var contentHash = "d".repeat(64);
        var evidence = new EvidenceReference(articleId, contentHash, 0, text.length(), text);
        var mention = new EventMention(
                articleId,
                contentHash,
                null,
                text,
                EventModality.PLANNED,
                new EventTrigger("cut", evidence),
                List.of(),
                MentionedTime.unknown(),
                List.of(evidence),
                "CRUDE_PRODUCTION_CUT");
        return new ExtractionResult(
                articleId,
                contentHash,
                "segmenter-v1",
                "extractor-v11",
                "prompt-v11",
                "event-extraction-response-v8-open-mentions-v1",
                "test-model",
                List.of(),
                List.of(mention),
                RequiredRoleRepairDiagnostics.notRequired("repair-v1"));
    }

    private static ExtractionResult openStateExtractionResult(UUID articleId, String text, String rawTypeLabel) {
        var contentHash = hash(articleId, 'd');
        var evidence = new EvidenceReference(articleId, contentHash, 0, text.length(), text);
        var mention = new EventMention(
                articleId,
                contentHash,
                null,
                text,
                EventModality.OCCURRED,
                new EventTrigger("space", evidence),
                List.of(new EventArgument(EventArgumentRole.ASSET, "Available vessel space", evidence)),
                MentionedTime.unknown(),
                List.of(evidence),
                rawTypeLabel);
        return new ExtractionResult(
                articleId,
                contentHash,
                "segmenter-v1",
                "extractor-v11",
                "prompt-v11",
                "event-extraction-response-v8-open-mentions-v1",
                "test-model",
                List.of(),
                List.of(mention),
                RequiredRoleRepairDiagnostics.notRequired("repair-v1"));
    }

    private UUID mentionOf(UUID runId) {
        return jdbcClient
                .sql("SELECT id FROM event_mentions WHERE extraction_run_id = :runId")
                .param("runId", runId)
                .query(UUID.class)
                .single();
    }

    private UUID activeEventOf(UUID mentionId) {
        return jdbcClient
                .sql("""
                SELECT event_id FROM event_mention_assignments
                WHERE mention_id = :mentionId AND active
                """)
                .param("mentionId", mentionId)
                .query(UUID.class)
                .single();
    }

    private static ExtractionResult extractionResult(
            UUID articleId, EventModality firstModality, EventModality secondModality) {
        var contentHash = "c".repeat(64);
        var first = mention(articleId, contentHash, firstModality);
        var second = mention(articleId, contentHash, secondModality);
        return new ExtractionResult(
                articleId,
                contentHash,
                "segmenter-v1",
                "extractor-v1",
                "prompt-v1",
                "schema-v1",
                "test-model",
                List.of(),
                List.of(first, second),
                RequiredRoleRepairDiagnostics.notRequired("repair-v1"));
    }

    private static EventMention mention(UUID articleId, String contentHash, EventModality modality) {
        var evidence =
                new EvidenceReference(articleId, contentHash, 0, evidenceText().length(), evidenceText());
        return new EventMention(
                articleId,
                contentHash,
                EventType.ACQUISITION,
                "Acme acquired Beta.",
                modality,
                new EventTrigger("acquired", evidence),
                List.of(
                        new EventArgument(EventArgumentRole.BUYER, "Acme", evidence),
                        new EventArgument(EventArgumentRole.TARGET, "Beta", evidence),
                        new EventArgument(EventArgumentRole.SELLER, "Unknown Broker", evidence),
                        new EventArgument(EventArgumentRole.PRODUCT, "ChatGP", evidence)),
                new MentionedTime("2026-10-24", EventTimeKind.EXACT, TimeGranularity.DAY, "2026-10-24", null, evidence),
                List.of(evidence));
    }

    private void registerCanonicalEntities() {
        registerCanonicalEntity.execute(new RegisterCanonicalEntityCommand(
                BUYER_ID, CanonicalEntityType.ORGANIZATION, "Acme Holdings", Set.of("Acme")));
        registerCanonicalEntity.execute(new RegisterCanonicalEntityCommand(
                TARGET_ID, CanonicalEntityType.ORGANIZATION, "Beta Group", Set.of("Beta")));
        registerCanonicalEntity.execute(
                new RegisterCanonicalEntityCommand(new UUID(0, 103), CanonicalEntityType.PRODUCT, "ChatGPT", Set.of()));
    }

    private long count(String table) {
        return jdbcClient.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single();
    }

    private static String evidenceText() {
        return "Acme acquired Beta from Unknown Broker using ChatGP on 2026-10-24.";
    }

    private static String hash(UUID seed, char prefix) {
        var suffix = seed.toString().replace("-", "");
        return String.valueOf(prefix).repeat(64 - suffix.length()) + suffix;
    }

    private record LifecycleVariant(String buyer, String target, String date) {}

    @TestConfiguration(proxyBeanMethods = false)
    static class EmbeddingTestConfiguration {

        @Bean
        @Primary
        EmbeddingModel embeddingModel() {
            var model = mock(EmbeddingModel.class);
            when(model.call(ArgumentMatchers.any())).thenAnswer(invocation -> embeddingResponse());
            return model;
        }
    }
}
