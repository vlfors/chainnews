package dev.vlfors.chainnews;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateMentionAssignmentStore;
import dev.vlfors.chainnews.events.assignments.CurrentEventAssignmentReader;
import dev.vlfors.chainnews.events.assignments.EventAssignmentState;
import dev.vlfors.chainnews.events.assignments.EventMentionAssignment;
import dev.vlfors.chainnews.events.assignments.EventMentionAssignmentChanged;
import dev.vlfors.chainnews.events.causalcontext.CausalAnalysisContextReader;
import dev.vlfors.chainnews.events.causalcontext.EventPairRequest;
import dev.vlfors.chainnews.events.internal.adapter.llm.EventExtractionResponseDecoder;
import dev.vlfors.chainnews.events.internal.application.assignment.MentionAssignmentChange;
import dev.vlfors.chainnews.events.internal.application.classification.EventMentionClassification;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleForExtraction;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegment;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraftConverter;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionValidator;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReference;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReferenceDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractionResult;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTime;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTimeDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.RelationClaim;
import dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleRepairDiagnostics;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionClassificationStore;
import dev.vlfors.chainnews.events.internal.application.port.ExtractionResultStore;
import dev.vlfors.chainnews.events.internal.application.port.MentionAssignmentLedger;
import dev.vlfors.chainnews.events.internal.application.port.PropositionBindingLedger;
import dev.vlfors.chainnews.events.relationclaims.EventRelationPropositionBindingChanged;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class EvidenceLifecyclePersistenceIT {

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private EventMentionClassificationStore classifications;

    @Autowired
    private MentionAssignmentLedger assignments;

    @Autowired
    private CurrentEventAssignmentReader currentAssignments;

    @Autowired
    private CandidateMentionAssignmentStore candidateAssignments;

    @Autowired
    private PropositionBindingLedger propositionBindings;

    @Autowired
    private ExtractionResultStore extractionResults;

    @Autowired
    private EventExtractionResponseDecoder decoder;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private CausalAnalysisContextReader causalContexts;

    @Test
    void anUnknownRawTypeIsRetainedThenClassifiedExactlyOnce() {
        var fixture = fixture(1);
        var mentionId = saveMention(fixture.runId(), 0, null, "PROTOCOL_GOVERNANCE_VOTE", "UNMAPPED");
        saveInitialClassification(mentionId, "PROTOCOL_GOVERNANCE_VOTE");

        var proposal = new EventMentionClassification(
                mentionId, EventType.REGULATORY_DECISION, "ONTOLOGY_REVIEWED", "event-type-policy-v1");

        assertThat(classifications.classify(proposal)).isEqualTo(EventMentionClassificationStore.Result.APPLIED);
        assertThat(classifications.classify(proposal)).isEqualTo(EventMentionClassificationStore.Result.UNCHANGED);
        assertThat(jdbc.sql("SELECT raw_type_label FROM event_mentions WHERE id = :id")
                        .param("id", mentionId)
                        .query(String.class)
                        .single())
                .isEqualTo("PROTOCOL_GOVERNANCE_VOTE");
        assertThat(jdbc.sql("SELECT event_type FROM event_mentions WHERE id = :id")
                        .param("id", mentionId)
                        .query(String.class)
                        .single())
                .isEqualTo("REGULATORY_DECISION");
        assertThat(count("event_mention_classification_versions", "mention_id", mentionId))
                .isEqualTo(2);
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM outbox_events
                        WHERE aggregate_id = :id AND event_type = 'event-mention.resolution-requested'
                """).param("id", mentionId).query(Long.class).single())
                .isEqualTo(1);
        assertThat(jdbc.sql("""
                        SELECT aggregate_version FROM outbox_events
                        WHERE aggregate_id = :id AND event_type = 'event-mention.resolution-requested'
                        ORDER BY aggregate_version
                """).param("id", mentionId).query(Long.class).list())
                .containsExactly(2L);
    }

    @Test
    void unknownRawTypeSurvivesSchemaDecodeValidationPersistenceAndClassification() {
        var fixture = fixture(0);
        var content = "Governance vote caused a market move.";
        var article = new ArticleForExtraction(
                fixture.articleId(),
                "Evidence lifecycle fixture",
                Instant.parse("2026-11-15T10:00:00Z"),
                "en",
                content);
        var segment = new ArticleSegment("P001", 0, content.length(), content);
        var decoded = decoder.decode("""
                {
                  "eventMentions": [{
                    "key": "E1",
                    "rawTypeLabel": "PROTOCOL_GOVERNANCE_VOTE",
                    "statement": "Governance vote caused a market move.",
                    "modality": "OCCURRED",
                    "arguments": [{"rawRoleLabel":"GOVERNANCE_PROCESS",
                                   "value":"Governance vote","segmentId":"P001"}],
                    "time": {"expression": null, "start": null, "end": null,
                             "kind": "UNKNOWN", "granularity": "UNKNOWN", "segmentId": null},
                    "evidence": [{"segmentId": "P001"}]
                  }]
                }
                """);
        var mention = new EventMentionDraftConverter(new EventMentionValidator())
                .convert(article, List.of(segment), decoded.mentions().getFirst());
        var runId = extractionResults.save(
                UUID.randomUUID(),
                new ExtractionResult(
                        article.articleId(),
                        article.contentHash(),
                        "segmenter-v1",
                        "extractor-v4",
                        "prompt-v10",
                        "event-extraction-response-v6-grounded-types-v1",
                        "test-model",
                        List.of(segment),
                        List.of(mention),
                        RequiredRoleRepairDiagnostics.notRequired("repair-v1")));
        var mentionId = jdbc.sql("SELECT id FROM event_mentions WHERE extraction_run_id = :runId")
                .param("runId", runId)
                .query(UUID.class)
                .single();

        assertThat(jdbc.sql("SELECT raw_type_label FROM event_mentions WHERE id = :id")
                        .param("id", mentionId)
                        .query(String.class)
                        .single())
                .isEqualTo("PROTOCOL_GOVERNANCE_VOTE");
        assertThat(jdbc.sql("SELECT classification_state FROM event_mentions WHERE id = :id")
                        .param("id", mentionId)
                        .query(String.class)
                        .single())
                .isEqualTo("UNCLASSIFIED");
        assertThat(jdbc.sql("SELECT arguments::text FROM event_mentions WHERE id = :id")
                        .param("id", mentionId)
                        .query(String.class)
                        .single())
                .contains("GOVERNANCE_PROCESS", "Governance vote");
        assertThat(jdbc.sql("""
                        SELECT state FROM event_mention_classification_versions
                        WHERE mention_id = :id AND current
                        """).param("id", mentionId).query(String.class).single())
                .isEqualTo("UNCLASSIFIED");
        assertThat(jdbc.sql("SELECT evidence::text FROM event_mentions WHERE id = :id")
                        .param("id", mentionId)
                        .query(String.class)
                        .single())
                .contains(content);

        assertThat(classifications.classify(new EventMentionClassification(
                        mentionId, EventType.REGULATORY_DECISION, "ONTOLOGY_REVIEWED", "event-type-policy-v1")))
                .isEqualTo(EventMentionClassificationStore.Result.APPLIED);
        assertThat(jdbc.sql("SELECT raw_type_label FROM event_mentions WHERE id = :id")
                        .param("id", mentionId)
                        .query(String.class)
                        .single())
                .isEqualTo("PROTOCOL_GOVERNANCE_VOTE");
        assertThat(jdbc.sql("SELECT classification_state FROM event_mentions WHERE id = :id")
                        .param("id", mentionId)
                        .query(String.class)
                        .single())
                .isEqualTo("MAPPED");
    }

    @Test
    void exactCanonicalLabelAppendsAClassificationVersionAtInitialPersistence() {
        var fixture = fixture(0);
        var content = "Governance vote caused a market move.";
        var article = new ArticleForExtraction(
                fixture.articleId(),
                "Evidence lifecycle fixture",
                Instant.parse("2026-11-15T10:00:00Z"),
                "en",
                content);
        var segment = new ArticleSegment("P001", 0, content.length(), content);
        var mention = new EventMentionDraftConverter(new EventMentionValidator())
                .convert(
                        article,
                        List.of(segment),
                        new EventMentionDraft(
                                EventType.REGULATORY_DECISION,
                                "Governance vote caused a market move.",
                                EventModality.OCCURRED,
                                null,
                                List.of(),
                                MentionedTimeDraft.unknown(),
                                List.of(new EvidenceReferenceDraft("P001"))));

        var runId = extractionResults.save(
                UUID.randomUUID(),
                new ExtractionResult(
                        article.articleId(),
                        article.contentHash(),
                        "segmenter-v1",
                        "extractor-v5",
                        "prompt-v11",
                        "event-extraction-response-v8-open-mentions-v1",
                        "test-model",
                        List.of(segment),
                        List.of(mention),
                        RequiredRoleRepairDiagnostics.notRequired("repair-v1")));
        var mentionId = jdbc.sql("SELECT id FROM event_mentions WHERE extraction_run_id = :runId")
                .param("runId", runId)
                .query(UUID.class)
                .single();

        assertThat(jdbc.sql("SELECT classification_state FROM event_mentions WHERE id = :id")
                        .param("id", mentionId)
                        .query(String.class)
                        .single())
                .isEqualTo("MAPPED");
        assertThat(jdbc.sql("""
                        SELECT state FROM event_mention_classification_versions
                        WHERE mention_id = :id ORDER BY version
                        """).param("id", mentionId).query(String.class).list())
                .containsExactly("UNCLASSIFIED", "MAPPED");
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM event_mention_classification_versions
                        WHERE mention_id = :id AND current
                        """).param("id", mentionId).query(Long.class).single())
                .isEqualTo(1);
    }

    @Test
    void persistedPropositionStartsPendingWhenBothPossibleEndpointsHaveNoAssignments() {
        var fixture = fixture(0);
        var content = "Governance vote caused a market move.";
        var contentHash = hash(content);
        var evidence = new EvidenceReference(fixture.articleId(), contentHash, 0, content.length(), content);
        var cause = new EventMention(
                fixture.articleId(),
                contentHash,
                EventType.REGULATORY_DECISION,
                "Governance vote",
                EventModality.POSSIBLE,
                null,
                List.of(),
                MentionedTime.unknown(),
                List.of(evidence));
        var effect = new EventMention(
                fixture.articleId(),
                contentHash,
                EventType.MARKET_MOVEMENT,
                "market move",
                EventModality.POSSIBLE,
                null,
                List.of(),
                MentionedTime.unknown(),
                List.of(evidence));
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
                List.of(new RelationClaim.Evidence("P001", "caused")),
                RelationClaim.PROPOSITION_CONTRACT,
                true,
                RelationClaim.Polarity.SUPPORTS,
                RelationClaim.EXTRACTOR_CONTRACT_V2);
        var result = new ExtractionResult(
                fixture.articleId(),
                contentHash,
                "segmenter-v1",
                "extractor-v11",
                "prompt-v11",
                "event-extraction-response-v8-open-mentions-v1",
                "test-model",
                List.of(new ArticleSegment("P001", 0, content.length(), content)),
                List.of(cause, effect),
                RequiredRoleRepairDiagnostics.notRequired("repair-v1"),
                List.of(),
                List.of(claim),
                List.of());

        var runId = extractionResults.save(UUID.randomUUID(), result);
        assertThat(extractionResults.save(UUID.randomUUID(), result)).isEqualTo(runId);
        var propositionId =
                jdbc.sql("""
                        SELECT id FROM event_relation_claims WHERE extraction_run_id = :runId
                        """).param("runId", runId).query(UUID.class).single();

        assertThat(bindingState(propositionId)).isEqualTo("PENDING");
        assertThat(count("event_relation_proposition_binding_versions", "proposition_id", propositionId))
                .isEqualTo(1);
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM event_mention_assignment_versions assignment
                        JOIN event_mentions mention ON mention.id = assignment.mention_id
                        WHERE mention.extraction_run_id = :runId
                        """).param("runId", runId).query(Long.class).single())
                .isZero();
    }

    @Test
    void assignmentHistoryAndCandidateProjectionIgnoreDuplicateAndOutOfOrderDelivery() {
        var fixture = fixture(1);
        var mentionId = saveMention(fixture.runId(), 0, "ACQUISITION", "ACQUISITION", "MAPPED");
        var firstEvent = saveEvent();
        var secondEvent = saveEvent();
        var correlation = UUID.randomUUID();

        var first = assignments.record(change(mentionId, firstEvent, "INITIAL_MATCH", correlation));
        var second = assignments.record(change(mentionId, secondEvent, "BETTER_MATCH", correlation));
        var replay = assignments.record(change(mentionId, secondEvent, "BETTER_MATCH", correlation));

        assertThat(first.changed()).isTrue();
        assertThat(second.changed()).isTrue();
        assertThat(replay.changed()).isFalse();
        assertThat(currentAssignments.findCurrent(List.of(mentionId)).get(mentionId))
                .satisfies(current -> {
                    assertThat(current.assignmentVersion()).isEqualTo(2);
                    assertThat(current.eventId()).contains(secondEvent);
                });

        var newest = event(second.assignment(), Optional.of(firstEvent), correlation);
        var stale = event(first.assignment(), Optional.empty(), correlation);
        assertThat(candidateAssignments.apply(newest.messageId(), newest))
                .isEqualTo(CandidateMentionAssignmentStore.Outcome.APPLIED);
        assertThat(candidateAssignments.apply(stale.messageId(), stale))
                .isEqualTo(CandidateMentionAssignmentStore.Outcome.STALE);
        assertThat(candidateAssignments.apply(newest.messageId(), newest))
                .isEqualTo(CandidateMentionAssignmentStore.Outcome.DUPLICATE);
        assertThat(jdbc.sql("""
                        SELECT event_id FROM candidate_mention_assignments
                        WHERE mention_id = :id AND assignment_version = 2
                        """).param("id", mentionId).query(UUID.class).single())
                .isEqualTo(secondEvent);

        var returned = assignments.record(change(mentionId, firstEvent, "RECONSIDERED_MATCH", correlation));
        var returnedReplay = assignments.record(change(mentionId, firstEvent, "RECONSIDERED_MATCH", correlation));
        assertThat(returned.changed()).isTrue();
        assertThat(returned.assignment().assignmentVersion()).isEqualTo(3);
        assertThat(returnedReplay.changed()).isFalse();
        assertThat(count("event_mention_assignment_versions", "mention_id", mentionId))
                .isEqualTo(3);
    }

    @Test
    void dossierFinalizationLockSerializesAssignmentAndBindingWriters() throws Exception {
        var fixture = fixture(2);
        var causeMention = saveMention(fixture.runId(), 0, "ACQUISITION", "ACQUISITION", "MAPPED");
        var effectMention = saveMention(fixture.runId(), 1, "MARKET_MOVEMENT", "MARKET_MOVEMENT", "MAPPED");
        var propositionId = saveProposition(fixture.runId(), causeMention, effectMention);
        var causeEvent = saveEvent();
        var oldEffect = saveEvent();
        var newEffect = saveEvent();
        var correlation = UUID.randomUUID();
        assignments.record(change(causeMention, causeEvent, "CAUSE_RESOLVED", correlation));
        assignments.record(change(effectMention, oldEffect, "EFFECT_RESOLVED", correlation));
        propositionBindings.refreshForMention(causeMention, correlation, UUID.randomUUID());

        try (var executor = Executors.newFixedThreadPool(2)) {
            var assignmentLockHeld = new CountDownLatch(1);
            var releaseAssignment = new CountDownLatch(1);
            var lock = executor.submit(() -> holdDossierEventLock(oldEffect, assignmentLockHeld, releaseAssignment));
            assertThat(assignmentLockHeld.await(10, TimeUnit.SECONDS)).isTrue();
            var assignment = executor.submit(
                    () -> assignments.record(change(effectMention, newEffect, "EFFECT_MOVED", correlation)));
            assertThatThrownBy(() -> assignment.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            releaseAssignment.countDown();
            lock.get(10, TimeUnit.SECONDS);
            assertThat(assignment.get(10, TimeUnit.SECONDS).changed()).isTrue();

            var bindingLockHeld = new CountDownLatch(1);
            var releaseBinding = new CountDownLatch(1);
            var bindingLock = executor.submit(() -> holdDossierEventLock(oldEffect, bindingLockHeld, releaseBinding));
            assertThat(bindingLockHeld.await(10, TimeUnit.SECONDS)).isTrue();
            var binding = executor.submit(
                    () -> propositionBindings.refreshForMention(effectMention, correlation, UUID.randomUUID()));
            assertThatThrownBy(() -> binding.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            releaseBinding.countDown();
            bindingLock.get(10, TimeUnit.SECONDS);
            assertThat(binding.get(10, TimeUnit.SECONDS)).isEqualTo(1);
        }

        assertThat(jdbc.sql("""
                        SELECT effect_event_id FROM event_relation_proposition_binding_versions
                        WHERE proposition_id = :id AND current
                        """).param("id", propositionId).query(UUID.class).single())
                .isEqualTo(newEffect);
    }

    @Test
    void skippedAssignmentVersionsDirtyTheActuallyProjectedOldEventAndMessageEndpoints() {
        var fixture = fixture(1);
        var mentionId = saveMention(fixture.runId(), 0, "ACQUISITION", "ACQUISITION", "MAPPED");
        var projectedEvent = saveEvent();
        var skippedEvent = saveEvent();
        var newestEvent = saveEvent();
        saveCandidateFacts(projectedEvent);
        saveCandidateFacts(skippedEvent);
        saveCandidateFacts(newestEvent);
        var correlation = UUID.randomUUID();
        var first = assignments.record(change(mentionId, projectedEvent, "INITIAL_MATCH", correlation));
        assignments.record(change(mentionId, skippedEvent, "INTERMEDIATE_MATCH", correlation));
        var newest = assignments.record(change(mentionId, newestEvent, "LATEST_MATCH", correlation));

        assertThat(candidateAssignments.apply(
                        UUID.randomUUID(), event(first.assignment(), Optional.empty(), correlation)))
                .isEqualTo(CandidateMentionAssignmentStore.Outcome.APPLIED);
        markCandidateTargetsProcessed(List.of(projectedEvent, skippedEvent, newestEvent));

        assertThat(candidateAssignments.apply(
                        UUID.randomUUID(), event(newest.assignment(), Optional.of(skippedEvent), correlation)))
                .isEqualTo(CandidateMentionAssignmentStore.Outcome.APPLIED);
        assertThat(candidateTargetDirty(projectedEvent)).isTrue();
        assertThat(candidateTargetDirty(skippedEvent)).isTrue();
        assertThat(candidateTargetDirty(newestEvent)).isTrue();
    }

    @Test
    void propositionBindingRevokesCanonicalEvidenceAndReturnsToHistoricalEventsAsANewVersion() {
        var fixture = fixture(2);
        var causeMention = saveMention(fixture.runId(), 0, "ACQUISITION", "ACQUISITION", "MAPPED");
        var effectMention = saveMention(fixture.runId(), 1, "MARKET_MOVEMENT", "MARKET_MOVEMENT", "MAPPED");
        var propositionId = saveProposition(fixture.runId(), causeMention, effectMention);
        var causeEvent = saveEvent();
        var effectEvent = saveEvent();
        var correlation = UUID.randomUUID();
        var causation = UUID.randomUUID();

        assignments.record(change(causeMention, causeEvent, "CAUSE_RESOLVED", correlation));
        assignments.record(change(effectMention, effectEvent, "EFFECT_RESOLVED", correlation));
        assertThat(propositionBindings.refreshForMention(causeMention, correlation, causation))
                .isEqualTo(1);
        assertThat(latestBindingEvent(propositionId)).satisfies(event -> {
            assertThat(event.state()).isEqualTo("BOUND");
            assertThat(event.canonicalEvidence()).isTrue();
        });

        assignments.record(unassignedChange(effectMention, "EFFECT_REVOKED", correlation));
        propositionBindings.refreshForMention(effectMention, correlation, causation);
        assertThat(latestBindingEvent(propositionId)).satisfies(event -> {
            assertThat(event.state()).isEqualTo("PARTIAL");
            assertThat(event.canonicalEvidence()).isFalse();
            assertThat(event.effectEventId()).isEmpty();
        });

        assignments.record(unassignedChange(causeMention, "CAUSE_REVOKED", correlation));
        propositionBindings.refreshForMention(causeMention, correlation, causation);
        assertThat(latestBindingEvent(propositionId)).satisfies(event -> {
            assertThat(event.state()).isEqualTo("PENDING");
            assertThat(event.canonicalEvidence()).isFalse();
        });

        assignments.record(change(causeMention, causeEvent, "CAUSE_RESTORED", correlation));
        assignments.record(change(effectMention, effectEvent, "EFFECT_RESTORED", correlation));
        propositionBindings.refreshForMention(effectMention, correlation, causation);
        assertThat(latestBindingEvent(propositionId)).satisfies(event -> {
            assertThat(event.bindingVersion()).isEqualTo(4);
            assertThat(event.state()).isEqualTo("BOUND");
            assertThat(event.canonicalEvidence()).isTrue();
            assertThat(event.causeEventId()).contains(causeEvent);
            assertThat(event.effectEventId()).contains(effectEvent);
        });

        assignments.record(change(effectMention, causeEvent, "SELF_PAIR_REVIEW", correlation));
        propositionBindings.refreshForMention(effectMention, correlation, causation);
        assertThat(latestBindingEvent(propositionId)).satisfies(event -> {
            assertThat(event.state()).isEqualTo("CONFLICTED");
            assertThat(event.canonicalEvidence()).isFalse();
        });

        assignments.record(change(effectMention, effectEvent, "SPLIT_RESTORED", correlation));
        propositionBindings.refreshForMention(effectMention, correlation, causation);
        assertThat(latestBindingEvent(propositionId)).satisfies(event -> {
            assertThat(event.bindingVersion()).isEqualTo(6);
            assertThat(event.state()).isEqualTo("BOUND");
            assertThat(event.canonicalEvidence()).isTrue();
        });
        assertThat(count("event_relation_proposition_binding_versions", "proposition_id", propositionId))
                .isEqualTo(6);
    }

    @Test
    void propositionBindingIsReversibleAndMaterialReplaysAreNoOps() {
        var fixture = fixture(2);
        var causeMention = saveMention(fixture.runId(), 0, "ACQUISITION", "ACQUISITION", "MAPPED");
        var effectMention = saveMention(fixture.runId(), 1, "MARKET_MOVEMENT", "MARKET_MOVEMENT", "MAPPED");
        var propositionId = saveProposition(fixture.runId(), causeMention, effectMention);
        var causeEvent = saveEvent();
        var effectEvent = saveEvent();
        var correlation = UUID.randomUUID();
        var causation = UUID.randomUUID();

        assertThat(propositionBindings.refreshForMention(causeMention, correlation, causation))
                .isEqualTo(1);
        assertThat(bindingState(propositionId)).isEqualTo("PENDING");
        assertThat(jdbc.sql("""
                        SELECT (payload->>'status') || ':' || (payload->'source'->>'kind') || '>'
                            || (payload->'target'->>'kind')
                        FROM outbox_events
                        WHERE event_type='open-causal-proposition.changed'
                          AND payload->>'propositionId'=:id
                        ORDER BY aggregate_version DESC LIMIT 1
                        """)
                        .param("id", propositionId.toString())
                        .query(String.class)
                        .single())
                .isEqualTo("PENDING_BOTH_BINDING:MENTION>MENTION");

        assignments.record(change(causeMention, causeEvent, "CAUSE_RESOLVED", correlation));
        assertThat(propositionBindings.refreshForMention(causeMention, correlation, causation))
                .isEqualTo(1);
        assertThat(bindingState(propositionId)).isEqualTo("PARTIAL");
        assertThat(jdbc.sql("""
                        SELECT payload->>'status'
                        FROM outbox_events
                        WHERE event_type='open-causal-proposition.changed'
                          AND payload->>'propositionId'=:id
                        ORDER BY aggregate_version DESC LIMIT 1
                        """)
                        .param("id", propositionId.toString())
                        .query(String.class)
                        .single())
                .isEqualTo("RETIRED");

        assignments.record(change(effectMention, effectEvent, "EFFECT_RESOLVED", correlation));
        assertThat(propositionBindings.refreshForMention(effectMention, correlation, causation))
                .isEqualTo(1);
        assertThat(bindingState(propositionId)).isEqualTo("BOUND");

        assignments.record(change(effectMention, causeEvent, "SELF_PAIR_REVIEW", correlation));
        assertThat(propositionBindings.refreshForMention(effectMention, correlation, causation))
                .isEqualTo(1);
        assertThat(bindingState(propositionId)).isEqualTo("CONFLICTED");

        var supersedingRun = fixture(0).runId();
        jdbc.sql("""
                        INSERT INTO event_extraction_run_supersessions (
                            superseded_run_id, superseding_run_id, request_event_id
                        ) VALUES (:oldRun, :newRun, :requestId)
                        """)
                .param("oldRun", fixture.runId())
                .param("newRun", supersedingRun)
                .param("requestId", UUID.randomUUID())
                .update();
        assertThat(propositionBindings.refreshForMention(causeMention, correlation, causation))
                .isEqualTo(1);
        assertThat(bindingState(propositionId)).isEqualTo("SUPERSEDED");
        assertThat(propositionBindings.refreshForMention(effectMention, correlation, causation))
                .isZero();
        assignments.record(change(causeMention, saveEvent(), "LATE_SUPERSEDED_ASSIGNMENT", correlation));
        assertThat(propositionBindings.refreshForMention(causeMention, correlation, causation))
                .isEqualTo(1);
        assertThat(latestBindingEvent(propositionId)).satisfies(event -> {
            assertThat(event.state()).isEqualTo("SUPERSEDED");
            assertThat(event.canonicalEvidence()).isFalse();
        });
        assertThat(count("event_relation_proposition_binding_versions", "proposition_id", propositionId))
                .isEqualTo(6);
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM outbox_events
                        WHERE aggregate_id = :id AND event_type = 'event-relation-proposition-binding.changed'
                        """).param("id", propositionId).query(Long.class).single())
                .isEqualTo(6);
    }

    @Test
    void concurrentEndpointAssignmentsConvergeToOneBindingWithBothLatestVersions() throws Exception {
        var fixture = fixture(2);
        var causeMention = saveMention(fixture.runId(), 0, "ACQUISITION", "ACQUISITION", "MAPPED");
        var effectMention = saveMention(fixture.runId(), 1, "MARKET_MOVEMENT", "MARKET_MOVEMENT", "MAPPED");
        var propositionId = saveProposition(fixture.runId(), causeMention, effectMention);
        var causeEvent = saveEvent();
        var effectEvent = saveEvent();
        var correlation = UUID.randomUUID();
        var ready = new CountDownLatch(2);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var cause = executor.submit(() ->
                    assignAndRefreshConcurrently(causeMention, causeEvent, "CAUSE_CONCURRENT", correlation, ready));
            var effect = executor.submit(() ->
                    assignAndRefreshConcurrently(effectMention, effectEvent, "EFFECT_CONCURRENT", correlation, ready));
            cause.get(30, TimeUnit.SECONDS);
            effect.get(30, TimeUnit.SECONDS);
        }

        assertThat(jdbc.sql("""
                        SELECT state, cause_event_id, effect_event_id,
                               cause_assignment_version, effect_assignment_version
                        FROM event_relation_proposition_binding_versions
                        WHERE proposition_id = :id AND current
                        """)
                        .param("id", propositionId)
                        .query((row, number) -> new BindingSnapshot(
                                row.getString("state"),
                                row.getObject("cause_event_id", UUID.class),
                                row.getObject("effect_event_id", UUID.class),
                                row.getLong("cause_assignment_version"),
                                row.getLong("effect_assignment_version")))
                        .single())
                .isEqualTo(new BindingSnapshot("BOUND", causeEvent, effectEvent, 1, 1));
    }

    @Test
    void alreadyLaggingBindingProjectionIsNeverPromotedToCanonicalDossierEvidence() {
        var fixture = fixture(2);
        var causeMention = saveMention(fixture.runId(), 0, "ACQUISITION", "ACQUISITION", "MAPPED");
        var effectMention = saveMention(fixture.runId(), 1, "MARKET_MOVEMENT", "MARKET_MOVEMENT", "MAPPED");
        var propositionId = saveProposition(fixture.runId(), causeMention, effectMention);
        var causeEvent = saveEvent();
        var oldEffect = saveEvent();
        var newEffect = saveEvent();
        var correlation = UUID.randomUUID();
        assignments.record(change(causeMention, causeEvent, "CAUSE_RESOLVED", correlation));
        assignments.record(change(effectMention, oldEffect, "EFFECT_RESOLVED", correlation));
        propositionBindings.refreshForMention(effectMention, correlation, UUID.randomUUID());
        jdbc.sql("""
                        INSERT INTO event_relation_proposition_links(
                            id,cause_event_id,effect_event_id,status,proposition_ids,positive_count,
                            link_fingerprint,version,contract_version)
                        VALUES (:id,:cause,:effect,'ACTIVE',CAST(:propositions AS UUID[]),1,:fingerprint,1,2)
                        """)
                .param("id", UUID.randomUUID())
                .param("cause", causeEvent)
                .param("effect", oldEffect)
                .param("propositions", "{" + propositionId + "}")
                .param("fingerprint", hash("link:" + propositionId))
                .update();
        var pair = new EventPairRequest(causeEvent, oldEffect);

        assertThat(causalContexts.findRelationClaims(List.of(pair)))
                .singleElement()
                .satisfies(set -> assertThat(set.claims()).singleElement().satisfies(claim -> {
                    assertThat(claim.claimId()).isEqualTo(propositionId);
                    assertThat(claim.canonical()).isTrue();
                    assertThat(claim.bindingState()).isEqualTo("BOUND");
                }));

        assignments.record(change(effectMention, newEffect, "EFFECT_MOVED_WITH_BINDING_LAG", correlation));

        assertThat(causalContexts.findRelationClaims(List.of(pair)))
                .singleElement()
                .satisfies(set -> assertThat(set.claims()).isEmpty());
        assertThat(jdbc.sql("""
                        SELECT effect_event_id FROM event_relation_proposition_binding_versions
                        WHERE proposition_id=:id AND current
                        """).param("id", propositionId).query(UUID.class).single())
                .isEqualTo(oldEffect);
        assertThat(currentAssignments
                        .findCurrent(List.of(effectMention))
                        .get(effectMention)
                        .eventId())
                .contains(newEffect);
    }

    @Test
    void producerConsumerAndBindingWritesRollbackWithTheirInboxOrOutboxBoundary() {
        var fixture = fixture(2);
        var producerMention = saveMention(fixture.runId(), 0, "ACQUISITION", "ACQUISITION", "MAPPED");
        var producerEvent = saveEvent();
        var correlation = UUID.randomUUID();
        var transactions = new TransactionTemplate(transactionManager);

        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
                    assignments.record(change(producerMention, producerEvent, "ROLLBACK_PRODUCER", correlation));
                    throw new ExpectedRollback();
                }))
                .isInstanceOf(ExpectedRollback.class);
        assertThat(count("event_mention_assignment_versions", "mention_id", producerMention))
                .isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE aggregate_id = :id")
                        .param("id", producerMention)
                        .query(Long.class)
                        .single())
                .isZero();

        var committed = assignments.record(change(producerMention, producerEvent, "COMMITTED", correlation));
        var message = event(committed.assignment(), Optional.empty(), correlation);
        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
                    candidateAssignments.apply(message.messageId(), message);
                    throw new ExpectedRollback();
                }))
                .isInstanceOf(ExpectedRollback.class);
        assertThat(jdbc.sql("SELECT count(*) FROM candidate_assignment_inbox WHERE message_id = :id")
                        .param("id", message.messageId())
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM candidate_mention_assignments WHERE mention_id = :id")
                        .param("id", producerMention)
                        .query(Long.class)
                        .single())
                .isZero();

        var effectMention = saveMention(fixture.runId(), 1, "MARKET_MOVEMENT", "MARKET_MOVEMENT", "MAPPED");
        var propositionId = saveProposition(fixture.runId(), producerMention, effectMention);
        assignments.record(change(effectMention, saveEvent(), "EFFECT_COMMITTED", correlation));
        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
                    propositionBindings.refreshForMention(producerMention, correlation, UUID.randomUUID());
                    throw new ExpectedRollback();
                }))
                .isInstanceOf(ExpectedRollback.class);
        assertThat(count("event_relation_proposition_binding_versions", "proposition_id", propositionId))
                .isZero();
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM outbox_events
                        WHERE aggregate_id = :id AND event_type = 'event-relation-proposition-binding.changed'
                        """).param("id", propositionId).query(Long.class).single())
                .isZero();
    }

    private void assignAndRefreshConcurrently(
            UUID mentionId, UUID eventId, String reason, UUID correlation, CountDownLatch ready) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assignments.record(change(mentionId, eventId, reason, correlation));
            ready.countDown();
            try {
                if (!ready.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("concurrent assignment barrier timed out");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("concurrent assignment interrupted", exception);
            }
            propositionBindings.refreshForMention(mentionId, correlation, UUID.randomUUID());
        });
    }

    private void holdDossierEventLock(UUID eventId, CountDownLatch held, CountDownLatch release) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.sql("""
                            SELECT pg_advisory_xact_lock(
                                hashtextextended('reviewer-dossier-event-v1:' || :id, 0))
                            """)
                    .param("id", eventId.toString())
                    .query((row, number) -> Boolean.TRUE)
                    .single();
            held.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("dossier lock release timed out");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("dossier lock wait interrupted", exception);
            }
        });
    }

    private EventRelationPropositionBindingChanged latestBindingEvent(UUID propositionId) {
        var payload =
                jdbc.sql("""
                        SELECT payload::text FROM outbox_events
                        WHERE aggregate_id = :id
                          AND event_type = 'event-relation-proposition-binding.changed'
                        ORDER BY aggregate_version DESC
                        LIMIT 1
                        """).param("id", propositionId).query(String.class).single();
        return objectMapper.readValue(payload, EventRelationPropositionBindingChanged.class);
    }

    private Fixture fixture(int mentionCount) {
        var articleId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO articles (
                            id, article_key, publisher, canonical_url, title, content,
                            content_fingerprint, language, published_at, processing_state
                        ) VALUES (
                            :id, :articleKey, 'Evidence lifecycle live fixture', :url,
                            'Evidence lifecycle fixture', 'Governance vote caused a market move.',
                            :fingerprint, 'en', :publishedAt, 'PROCESSING'
                        )
                        """)
                .param("id", articleId)
                .param("articleKey", hash("article:" + articleId))
                .param("url", "https://evidence.test/" + articleId)
                .param("fingerprint", hash("content:" + articleId))
                .param("publishedAt", OffsetDateTime.parse("2026-11-15T10:00:00Z"))
                .update();
        var runId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO event_extraction_runs (
                            id, article_id, content_hash, segmenter_version, extractor_version,
                            prompt_version, schema_version, model, mention_count, result
                        ) VALUES (
                            :id, :articleId, :contentHash, 'segmenter-v1', 'extractor-v4',
                            'prompt-v10', 'event-extraction-response-v7-grounded-types-v1',
                            'test-model', :mentionCount, CAST('{}' AS JSONB)
                        )
                        """)
                .param("id", runId)
                .param("articleId", articleId)
                .param("contentHash", hash("run:" + runId))
                .param("mentionCount", mentionCount)
                .update();
        return new Fixture(articleId, runId);
    }

    private UUID saveMention(UUID runId, int index, String eventType, String rawType, String classificationState) {
        var mentionId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO event_mentions (
                            id, extraction_run_id, mention_index, event_type, raw_type_label, mention_key,
                            classification_state, statement, modality, arguments, event_time, evidence
                        ) VALUES (
                            :id, :runId, :index, :eventType, :rawType, :mentionKey, :classificationState,
                            'Governance vote caused a market move', 'OCCURRED', CAST('[]' AS JSONB),
                            CAST('{}' AS JSONB), CAST('[{"segmentId":"P001"}]' AS JSONB)
                        )
                        """)
                .param("id", mentionId)
                .param("runId", runId)
                .param("index", index)
                .param("eventType", eventType)
                .param("rawType", rawType)
                .param("mentionKey", hash(runId + ":" + index))
                .param("classificationState", classificationState)
                .update();
        return mentionId;
    }

    private void saveInitialClassification(UUID mentionId, String rawType) {
        jdbc.sql("""
                        INSERT INTO event_mention_classification_versions (
                            mention_id, version, raw_type_label, mapped_event_type, state, reason_code,
                            policy_version, material_fingerprint, supersedes_version, current
                        ) VALUES (
                            :id, 1, :rawType, NULL, 'UNMAPPED', 'UNKNOWN_ONTOLOGY_LABEL',
                            'event-classification-v1', :fingerprint, NULL, TRUE
                        )
                        """)
                .param("id", mentionId)
                .param("rawType", rawType)
                .param("fingerprint", hash(rawType + "|UNMAPPED"))
                .update();
    }

    private UUID saveEvent() {
        var eventId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO events (id, canonical_type, canonical_constraints, membership_version, lifecycle_status)
                        VALUES (:id, 'ACQUISITION', CAST('{}' AS JSONB), 0, 'OCCURRED')
                        """).param("id", eventId).update();
        return eventId;
    }

    private void saveCandidateFacts(UUID eventId) {
        jdbc.sql("""
                        INSERT INTO candidate_event_facts (
                            event_id, event_facts_version, membership_version, snapshot_version,
                            facts_fingerprint, canonical_type, time_start, time_end_exclusive,
                            time_granularity, lifecycle_status, consistency_status, identity_status
                        ) VALUES (
                            :id, 1, 0, 1, :fingerprint, 'ACQUISITION', NULL, NULL,
                            'UNKNOWN', 'OCCURRED', 'CONSISTENT', 'CONFIRMED'
                        )
                        """)
                .param("id", eventId)
                .param("fingerprint", hash("candidate:" + eventId))
                .update();
    }

    private void markCandidateTargetsProcessed(List<UUID> eventIds) {
        jdbc.sql("""
                        UPDATE candidate_target_state
                        SET processed_revision = dirty_revision, claimed_revision = NULL
                        WHERE target_event_id IN (:ids)
                        """).param("ids", eventIds).update();
    }

    private boolean candidateTargetDirty(UUID eventId) {
        return jdbc.sql("""
                        SELECT dirty_revision > processed_revision
                        FROM candidate_target_state
                        WHERE target_event_id = :id
                        """).param("id", eventId).query(Boolean.class).single();
    }

    private UUID saveProposition(UUID runId, UUID causeMention, UUID effectMention) {
        var propositionId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO event_relation_claims (
                            id, extraction_run_id, claim_index, cause_mention_id, effect_mention_id,
                            kind, cue, attribution, hedged, negated, evidence, contract_version,
                            author_presents_as_explanation, polarity, extractor_contract_version
                        ) VALUES (
                            :id, :runId, 0, :cause, :effect, NULL, NULL, 'AUTHOR', FALSE, FALSE,
                            CAST('[{"segmentId":"P001","quote":"caused"}]' AS JSONB),
                            2, TRUE, 'SUPPORTS', 'event-extraction-prompt-v10'
                        )
                        """)
                .param("id", propositionId)
                .param("runId", runId)
                .param("cause", causeMention)
                .param("effect", effectMention)
                .update();
        saveEndpoint(propositionId, "CAUSE", causeMention);
        saveEndpoint(propositionId, "EFFECT", effectMention);
        return propositionId;
    }

    private void saveEndpoint(UUID propositionId, String side, UUID mentionId) {
        jdbc.sql("""
                        INSERT INTO event_relation_proposition_endpoints (
                            proposition_id, side, endpoint_version, mention_id, endpoint_key, source_evidence,
                            unresolved_reason, material_fingerprint, supersedes_version, current
                        ) VALUES (
                            :id, :side, 1, :mentionId, :endpointKey, CAST('[{"segmentId":"P001"}]' AS JSONB),
                            NULL, :fingerprint, NULL, TRUE
                        )
                        """)
                .param("id", propositionId)
                .param("side", side)
                .param("mentionId", mentionId)
                .param("endpointKey", hash(propositionId + ":" + side))
                .param("fingerprint", hash(propositionId + ":" + side + ":" + mentionId))
                .update();
    }

    private MentionAssignmentChange change(UUID mentionId, UUID eventId, String reason, UUID correlation) {
        return new MentionAssignmentChange(
                mentionId,
                EventAssignmentState.ASSIGNED,
                Optional.of(eventId),
                reason,
                "event-assignment-policy-v3",
                correlation,
                UUID.randomUUID());
    }

    private MentionAssignmentChange unassignedChange(UUID mentionId, String reason, UUID correlation) {
        return new MentionAssignmentChange(
                mentionId,
                EventAssignmentState.UNASSIGNED,
                Optional.empty(),
                reason,
                "event-assignment-policy-v3",
                correlation,
                UUID.randomUUID());
    }

    private EventMentionAssignmentChanged event(
            EventMentionAssignment assignment, Optional<UUID> oldEventId, UUID correlation) {
        return new EventMentionAssignmentChanged(
                UUID.randomUUID(),
                1,
                assignment.mentionId(),
                assignment.assignmentVersion(),
                assignment.state(),
                oldEventId,
                assignment.eventId(),
                assignment.reasonCode(),
                assignment.policyVersion(),
                assignment.materialFingerprint(),
                correlation,
                UUID.randomUUID(),
                Instant.parse("2026-11-15T10:00:00Z"));
    }

    private String bindingState(UUID propositionId) {
        return jdbc.sql("""
                        SELECT state FROM event_relation_proposition_binding_versions
                        WHERE proposition_id = :id AND current
                        """).param("id", propositionId).query(String.class).single();
    }

    private long count(String table, String column, UUID id) {
        return jdbc.sql("SELECT count(*) FROM " + table + " WHERE " + column + " = :id")
                .param("id", id)
                .query(Long.class)
                .single();
    }

    private static String hash(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private record Fixture(UUID articleId, UUID runId) {}

    private record BindingSnapshot(
            String state,
            UUID causeEventId,
            UUID effectEventId,
            long causeAssignmentVersion,
            long effectAssignmentVersion) {}

    private static final class ExpectedRollback extends RuntimeException {}
}
