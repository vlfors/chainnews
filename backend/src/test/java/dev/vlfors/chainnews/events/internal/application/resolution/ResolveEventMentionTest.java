package dev.vlfors.chainnews.events.internal.application.resolution;

import dev.vlfors.chainnews.events.internal.application.embedding.EmbedEventMention;
import dev.vlfors.chainnews.events.internal.application.embedding.EmbeddingUnavailableException;
import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbedding;
import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbeddingIdentity;
import dev.vlfors.chainnews.events.internal.application.embedding.PersistedEventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionProgressionPolicy;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTimeKind;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReference;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionDisposition;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTime;
import dev.vlfors.chainnews.events.internal.application.extraction.TimeGranularity;
import dev.vlfors.chainnews.events.internal.application.port.CanonicalEventSnapshotReader;
import dev.vlfors.chainnews.events.internal.application.port.EventResolutionWriter;
import dev.vlfors.chainnews.events.internal.application.port.PersistedEventMentionReader;
import dev.vlfors.chainnews.events.internal.application.port.ProgressionDecisionStore;
import dev.vlfors.chainnews.events.internal.application.port.ResolutionRetrievalRetries;
import dev.vlfors.chainnews.events.internal.application.port.ResolutionRetrievalTelemetry;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateRetrievalException;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.EventLifecycleStatus;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.EventResolutionOutcome;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionPolicy;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateEvent;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateMentionRetrievalResult;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateRetrievalPolicy;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateRetrievalSnapshot;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.GroupCandidateEvents;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.InconsistentAssignmentSnapshotException;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.RetrieveCandidateMentions;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.RetrievedMentionCandidate;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.SupportingMention;
import dev.vlfors.chainnews.events.internal.application.resolution.time.EventTimeNormalizer;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEventVerifier;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.CanonicalEventSnapshot;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.EventConsistencyStatus;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.MentionResolutionFacts;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.StaleCandidateSnapshotException;
import dev.vlfors.chainnews.events.internal.application.resolution.write.EventResolutionWriteCommand;
import dev.vlfors.chainnews.events.internal.application.resolution.write.EventResolutionWriteResult;
import dev.vlfors.chainnews.events.internal.application.resolution.write.StaleEventMembershipException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ResolveEventMentionTest {

    private static final UUID MENTION_ID = id(1);
    private static final UUID SUPPORTING_MENTION_ID = id(2);
    private static final UUID EVENT_ID = id(3);
    private static final UUID BUYER_ID = id(101);
    private static final UUID TARGET_ID = id(102);

    private PersistedEventMentionReader mentionReader;
    private ProgressionDecisionStore progressionDecisions;
    private EmbedEventMention embedEventMention;
    private RetrieveCandidateMentions retrieveCandidateMentions;
    private GroupCandidateEvents groupCandidateEvents;
    private CanonicalEventSnapshotReader canonicalSnapshotReader;
    private EventResolutionWriter resolutionWriter;
    private ResolveEventMention useCase;

    @BeforeEach
    void setUp() {
        mentionReader = mock(PersistedEventMentionReader.class);
        progressionDecisions = mock(ProgressionDecisionStore.class);
        embedEventMention = mock(EmbedEventMention.class);
        retrieveCandidateMentions = mock(RetrieveCandidateMentions.class);
        groupCandidateEvents = mock(GroupCandidateEvents.class);
        canonicalSnapshotReader = mock(CanonicalEventSnapshotReader.class);
        resolutionWriter = mock(EventResolutionWriter.class);
        useCase = new ResolveEventMention(
                mentionReader,
                new EventMentionProgressionPolicy(),
                progressionDecisions,
                new EventTimeNormalizer(),
                embedEventMention,
                retrieveCandidateMentions,
                groupCandidateEvents,
                canonicalSnapshotReader,
                new CandidateEventVerifier(),
                new ResolutionDecisionPolicy(),
                resolutionWriter,
                3);
    }

    @ParameterizedTest
    @EnumSource(
            value = EventModality.class,
            names = {"POSSIBLE", "DENIED"})
    void retainsNonActualMentionWithoutCallingDownstreamStages(EventModality modality) {
        when(mentionReader.findById(MENTION_ID)).thenReturn(Optional.of(persisted(modality)));

        var result = useCase.execute(command(emptyIdentities()));

        assertThat(result.progression().disposition()).isEqualTo(MentionDisposition.RETAIN_ONLY);
        verify(progressionDecisions).record(MENTION_ID, result.progression());
        assertThat(result.decision()).isEmpty();
        assertThat(result.persistedResult()).isEmpty();
        assertThat(result.attempts()).isZero();
        verifyNoInteractions(
                embedEventMention,
                retrieveCandidateMentions,
                groupCandidateEvents,
                canonicalSnapshotReader,
                resolutionWriter);
    }

    @Test
    void recordsResolveProgressionBeforeWritingDecision() {
        var embedding = embedding();
        var retrieval = retrieval(embedding.identity(), List.of());
        var snapshot = snapshot(embedding.identity(), List.of(), List.of());
        when(mentionReader.findById(MENTION_ID)).thenReturn(Optional.of(persisted(EventModality.OCCURRED)));
        when(embedEventMention.execute(MENTION_ID)).thenReturn(embedding);
        when(retrieveCandidateMentions.execute(embedding.identity(), EventType.ACQUISITION))
                .thenReturn(retrieval);
        when(groupCandidateEvents.execute(retrieval)).thenReturn(snapshot);
        when(resolutionWriter.write(any())).thenReturn(createdResult());

        var result = useCase.execute(command(emptyIdentities()));

        assertThat(result.progression().disposition()).isEqualTo(MentionDisposition.RESOLVE);
        var order = inOrder(progressionDecisions, resolutionWriter);
        order.verify(progressionDecisions).record(eq(MENTION_ID), eq(result.progression()));
        order.verify(resolutionWriter).write(any());
    }

    @Test
    void createsPlannedEventFromPlannedMention() {
        var embedding = embedding();
        var retrieval = retrieval(embedding.identity(), List.of());
        var snapshot = snapshot(embedding.identity(), List.of(), List.of());
        when(mentionReader.findById(MENTION_ID)).thenReturn(Optional.of(persisted(EventModality.PLANNED)));
        when(embedEventMention.execute(MENTION_ID)).thenReturn(embedding);
        when(retrieveCandidateMentions.execute(embedding.identity(), EventType.ACQUISITION))
                .thenReturn(retrieval);
        when(groupCandidateEvents.execute(retrieval)).thenReturn(snapshot);
        when(resolutionWriter.write(any())).thenReturn(createdResult());

        var result = useCase.execute(command(acquisitionIdentities()));

        assertThat(result.progression().disposition()).isEqualTo(MentionDisposition.RESOLVE);
        assertThat(result.decision().orElseThrow().outcome()).isEqualTo(EventResolutionOutcome.CREATE_NEW);
        assertThat(captureWriteCommand().newEvent().orElseThrow().lifecycle()).isEqualTo(EventLifecycleStatus.PLANNED);
    }

    @Test
    void firstSeenMentionWithMissingIdentitiesCreatesAProvisionalEventAfterEmptyRetrieval() {
        var embedding = embedding();
        var retrieval = retrieval(embedding.identity(), List.of());
        var snapshot = snapshot(embedding.identity(), List.of(), List.of());
        when(mentionReader.findById(MENTION_ID)).thenReturn(Optional.of(persisted(EventModality.OCCURRED)));
        when(embedEventMention.execute(MENTION_ID)).thenReturn(embedding);
        when(retrieveCandidateMentions.execute(embedding.identity(), EventType.ACQUISITION))
                .thenReturn(retrieval);
        when(groupCandidateEvents.execute(retrieval)).thenReturn(snapshot);
        when(resolutionWriter.write(any())).thenReturn(createdResult());

        var result = useCase.execute(command(emptyIdentities()));

        assertThat(result.decision().orElseThrow().outcome()).isEqualTo(EventResolutionOutcome.CREATE_NEW);
        assertThat(result.decision().orElseThrow().reason()).isEqualTo(ResolutionDecisionReason.FIRST_SEEN_INCOMPLETE);
        var written = captureWriteCommand();
        assertThat(written.candidateSnapshot()).contains(snapshot);
        assertThat(written.evaluations()).isEmpty();
        assertThat(written.newEvent()).isPresent();
        assertThat(written.decision().outcome()).isEqualTo(EventResolutionOutcome.CREATE_NEW);
        assertThat(written.decision().selectedEventId()).isEmpty();
    }

    @Test
    void aProgrammingErrorDuringRetrievalPropagates() {
        when(mentionReader.findById(MENTION_ID)).thenReturn(Optional.of(persisted(EventModality.OCCURRED)));
        when(embedEventMention.execute(MENTION_ID)).thenThrow(new IllegalStateException("embedding down"));

        assertThatExceptionOfType(IllegalStateException.class)
                .isThrownBy(() -> useCase.execute(command(emptyIdentities())));
        verifyNoInteractions(resolutionWriter, retrieveCandidateMentions, groupCandidateEvents);
    }

    @Test
    void aTransientEmbeddingFailureDefersWithoutASnapshotAndCanBeRetried() {
        var embedding = embedding();
        var retrieval = retrieval(embedding.identity(), List.of());
        var snapshot = snapshot(embedding.identity(), List.of(), List.of());
        when(mentionReader.findById(MENTION_ID)).thenReturn(Optional.of(persisted(EventModality.OCCURRED)));
        when(embedEventMention.execute(MENTION_ID))
                .thenThrow(new EmbeddingUnavailableException(new IllegalStateException("embedding down")))
                .thenReturn(embedding);
        when(retrieveCandidateMentions.execute(embedding.identity(), EventType.ACQUISITION))
                .thenReturn(retrieval);
        when(groupCandidateEvents.execute(retrieval)).thenReturn(snapshot);
        when(resolutionWriter.write(any())).thenReturn(deferredResult(), createdResult());

        var failed = useCase.execute(command(emptyIdentities()));
        var recovered = useCase.execute(command(emptyIdentities()));

        assertThat(failed.decision().orElseThrow().reason()).isEqualTo(ResolutionDecisionReason.RETRIEVAL_UNAVAILABLE);
        assertThat(captureWriteCommands().get(0).candidateSnapshot()).isEmpty();
        assertThat(recovered.decision().orElseThrow().reason())
                .isEqualTo(ResolutionDecisionReason.FIRST_SEEN_INCOMPLETE);
        assertThat(captureWriteCommands().get(1).candidateSnapshot()).contains(snapshot);
        assertThat(captureWriteCommands().get(1).decision().selectedEventId()).isEmpty();
        assertThat(captureWriteCommands().get(1).newEvent()).isPresent();
    }

    @Test
    void anExhaustedRetrievalStaysUnresolvedWithoutACanonicalEvent() {
        when(mentionReader.findById(MENTION_ID)).thenReturn(Optional.of(persisted(EventModality.OCCURRED)));
        when(embedEventMention.execute(MENTION_ID))
                .thenThrow(new CandidateRetrievalException("retrieval down", new IllegalStateException("down")));
        when(resolutionWriter.write(any())).thenReturn(deferredResult());
        var exhausted = new ResolveEventMention(
                mentionReader,
                new EventMentionProgressionPolicy(),
                progressionDecisions,
                new EventTimeNormalizer(),
                embedEventMention,
                retrieveCandidateMentions,
                groupCandidateEvents,
                canonicalSnapshotReader,
                new CandidateEventVerifier(),
                new ResolutionDecisionPolicy(),
                resolutionWriter,
                3,
                new ResolutionRetrievalRetries() {
                    @Override
                    public ResolutionRetrievalRetries.Schedule failed(
                            UUID mentionId, String processingVersion, String reason) {
                        return new ResolutionRetrievalRetries.Schedule(3, 3, true);
                    }

                    @Override
                    public void resolved(UUID mentionId) {}
                },
                ResolutionRetrievalTelemetry.NONE);

        var result = exhausted.execute(command(emptyIdentities()));

        assertThat(result.decision().orElseThrow().reason()).isEqualTo(ResolutionDecisionReason.RETRIEVAL_EXHAUSTED);
        var written = captureWriteCommand();
        assertThat(written.candidateSnapshot()).isEmpty();
        assertThat(written.newEvent()).isEmpty();
        assertThat(written.decision().selectedEventId()).isEmpty();
    }

    @Test
    void aStaleSnapshotIsRetriedWithinTheAttemptLimit() {
        var embedding = embedding();
        var retrieval = retrieval(embedding.identity(), List.of());
        var snapshot = snapshot(embedding.identity(), List.of(), List.of());
        when(mentionReader.findById(MENTION_ID)).thenReturn(Optional.of(persisted(EventModality.OCCURRED)));
        when(embedEventMention.execute(MENTION_ID)).thenReturn(embedding);
        when(retrieveCandidateMentions.execute(embedding.identity(), EventType.ACQUISITION))
                .thenReturn(retrieval);
        when(groupCandidateEvents.execute(retrieval))
                .thenThrow(new StaleCandidateSnapshotException(EVENT_ID, 1, 2))
                .thenReturn(snapshot);
        when(resolutionWriter.write(any())).thenReturn(createdResult());

        var result = useCase.execute(command(emptyIdentities()));

        assertThat(result.decision().orElseThrow().reason()).isEqualTo(ResolutionDecisionReason.FIRST_SEEN_INCOMPLETE);
        assertThat(captureWriteCommand().candidateSnapshot()).contains(snapshot);
        verify(groupCandidateEvents, times(2)).execute(retrieval);
    }

    @Test
    void aStaleMembershipFoundDuringVerificationIsRetriedInTheSameAttemptLimit() {
        var embedding = embedding();
        var hit = new RetrievedMentionCandidate(SUPPORTING_MENTION_ID, 0.95, 1);
        var retrieval = retrieval(embedding.identity(), List.of(hit));
        var candidate = new CandidateEvent(
                EVENT_ID, List.of(new SupportingMention(SUPPORTING_MENTION_ID, 0.95, 1, id(4), 0)), 0.95, 1, 1);
        var snapshot = snapshot(embedding.identity(), List.of(hit), List.of(candidate));
        var time = new EventTimeNormalizer()
                .normalize(persisted(EventModality.OCCURRED).mention().time());
        var stale = new CanonicalEventSnapshot(
                EVENT_ID,
                EventType.ACQUISITION,
                time,
                emptyIdentities(),
                2,
                EventConsistencyStatus.CONSISTENT,
                EventLifecycleStatus.OCCURRED);
        var current = new CanonicalEventSnapshot(
                EVENT_ID,
                EventType.ACQUISITION,
                time,
                emptyIdentities(),
                1,
                EventConsistencyStatus.CONSISTENT,
                EventLifecycleStatus.OCCURRED);
        when(mentionReader.findById(MENTION_ID)).thenReturn(Optional.of(persisted(EventModality.OCCURRED)));
        when(embedEventMention.execute(MENTION_ID)).thenReturn(embedding);
        when(retrieveCandidateMentions.execute(embedding.identity(), EventType.ACQUISITION))
                .thenReturn(retrieval);
        when(groupCandidateEvents.execute(retrieval)).thenReturn(snapshot);
        when(canonicalSnapshotReader.findAllById(any()))
                .thenReturn(Map.of(EVENT_ID, stale))
                .thenReturn(Map.of(EVENT_ID, current));
        when(resolutionWriter.write(any())).thenReturn(deferredResult());

        var result = useCase.execute(command(emptyIdentities()));

        assertThat(result.decision().orElseThrow().reason())
                .isEqualTo(ResolutionDecisionReason.MISSING_REQUIRED_IDENTITIES);
        assertThat(captureWriteCommand().candidateSnapshot()).contains(snapshot);
        verify(groupCandidateEvents, times(2)).execute(retrieval);
        verify(canonicalSnapshotReader, times(2)).findAllById(any());
        verify(resolutionWriter).write(any());
    }

    @Test
    void createsEventAfterSuccessfulEmptyRetrieval() {
        var embedding = embedding();
        var retrieval = retrieval(embedding.identity(), List.of());
        var snapshot = snapshot(embedding.identity(), List.of(), List.of());
        when(mentionReader.findById(MENTION_ID)).thenReturn(Optional.of(persisted(EventModality.OCCURRED)));
        when(embedEventMention.execute(MENTION_ID)).thenReturn(embedding);
        when(retrieveCandidateMentions.execute(embedding.identity(), EventType.ACQUISITION))
                .thenReturn(retrieval);
        when(groupCandidateEvents.execute(retrieval)).thenReturn(snapshot);
        when(resolutionWriter.write(any())).thenReturn(createdResult());

        var result = useCase.execute(command(acquisitionIdentities()));

        assertThat(result.decision().orElseThrow().outcome()).isEqualTo(EventResolutionOutcome.CREATE_NEW);
        var written = captureWriteCommand();
        assertThat(written.candidateSnapshot()).contains(snapshot);
        assertThat(written.newEvent()).isPresent();
        assertThat(written.newEvent().orElseThrow().eventType()).isEqualTo(EventType.ACQUISITION);
        var expectedTime = new EventTimeNormalizer()
                .normalize(persisted(EventModality.OCCURRED).mention().time());
        assertThat(written.sourceFacts().time()).isEqualTo(expectedTime);
        assertThat(written.newEvent().orElseThrow().time()).isEqualTo(expectedTime);
        assertThat(written.newEvent().orElseThrow().constraintsVersion())
                .isEqualTo(ResolveEventMention.CANONICAL_CONSTRAINTS_VERSION);
        assertThat(written.newEvent().orElseThrow().lifecycle()).isEqualTo(EventLifecycleStatus.OCCURRED);
        verifyNoInteractions(canonicalSnapshotReader);
    }

    @Test
    void initialResolutionNeighbourSearchAndReconciliationProjectTheSameMention() {
        var original = persisted(EventModality.OCCURRED);
        var mention = original.mention();
        var rawType = "ACQUISITION_OF_BETA";
        var openMention = new EventMention(
                mention.articleId(),
                mention.contentHash(),
                null,
                mention.statement(),
                mention.modality(),
                mention.trigger(),
                mention.arguments(),
                mention.time(),
                mention.evidence(),
                rawType);
        var persistedMention = new PersistedEventMention(
                original.mentionId(), original.extractionRunId(), openMention, original.publication(), true);
        var embedding = embedding();
        var retrieval = new CandidateMentionRetrievalResult(
                embedding.identity(),
                null,
                retrievalPolicy(),
                List.of(),
                rawType,
                persistedMention.classificationState(),
                persistedMention.classificationVersion());
        var snapshot = new CandidateRetrievalSnapshot(
                embedding.identity(),
                null,
                retrievalPolicy(),
                List.of(),
                List.of(),
                List.of(),
                rawType,
                persistedMention.classificationState(),
                persistedMention.classificationVersion());
        when(mentionReader.findById(MENTION_ID)).thenReturn(Optional.of(persistedMention));
        when(embedEventMention.execute(MENTION_ID)).thenReturn(embedding);
        when(retrieveCandidateMentions.execute(eq(embedding.identity()), any(MentionResolutionFacts.class)))
                .thenReturn(retrieval);
        when(groupCandidateEvents.execute(retrieval)).thenReturn(snapshot);
        when(resolutionWriter.write(any())).thenReturn(createdResult());
        var identities = acquisitionIdentities();

        useCase.execute(command(identities));
        useCase.neighbourState(MENTION_ID);
        assertThat(useCase.reconcile(command(identities), EVENT_ID)).isEmpty();

        var facts = ArgumentCaptor.forClass(MentionResolutionFacts.class);
        verify(retrieveCandidateMentions, times(3)).execute(eq(embedding.identity()), facts.capture());
        var initial = facts.getAllValues().getFirst();
        var neighbour = facts.getAllValues().get(1);
        var reconciliation = facts.getAllValues().getLast();
        assertThat(initial.identities()).isEqualTo(identities);
        assertThat(initial.rawTypeLabel()).isEqualTo(rawType);
        assertThat(initial.restatedCause()).isTrue();
        assertThat(initial.contentGrounded()).isTrue();
        assertThat(reconciliation).isEqualTo(initial);
        assertThat(neighbour)
                .usingRecursiveComparison()
                .ignoringFields("identities")
                .isEqualTo(initial);
        assertThat(neighbour.identities())
                .isEqualTo(new ConfirmedIdentityFacts("neighbour-state-v1", Map.of(), Set.of()));
        assertThat(captureWriteCommand().sourceFacts()).isEqualTo(initial);
    }

    @Test
    void retriesTheWholeSnapshotSectionAfterStaleAttach() {
        var embedding = embedding();
        var hit = new RetrievedMentionCandidate(SUPPORTING_MENTION_ID, 0.95, 1);
        var retrieval = retrieval(embedding.identity(), List.of(hit));
        var candidate = new CandidateEvent(
                EVENT_ID, List.of(new SupportingMention(SUPPORTING_MENTION_ID, 0.95, 1, id(4), 0)), 0.95, 1, 1);
        var snapshot = snapshot(embedding.identity(), List.of(hit), List.of(candidate));
        var identities = acquisitionIdentities();
        var canonical = new CanonicalEventSnapshot(
                EVENT_ID,
                EventType.ACQUISITION,
                new EventTimeNormalizer()
                        .normalize(persisted(EventModality.OCCURRED).mention().time()),
                identities,
                1,
                EventConsistencyStatus.CONSISTENT,
                EventLifecycleStatus.OCCURRED);
        when(mentionReader.findById(MENTION_ID)).thenReturn(Optional.of(persisted(EventModality.OCCURRED)));
        when(embedEventMention.execute(MENTION_ID)).thenReturn(embedding);
        when(retrieveCandidateMentions.execute(embedding.identity(), EventType.ACQUISITION))
                .thenReturn(retrieval);
        when(groupCandidateEvents.execute(retrieval)).thenReturn(snapshot);
        when(canonicalSnapshotReader.findAllById(any())).thenReturn(Map.of(EVENT_ID, canonical));
        when(resolutionWriter.write(any()))
                .thenThrow(new StaleEventMembershipException(EVENT_ID, 1))
                .thenReturn(attachedResult());

        var result = useCase.execute(command(identities));

        assertThat(result.decision().orElseThrow().outcome()).isEqualTo(EventResolutionOutcome.ATTACH_EXISTING);
        assertThat(result.attempts()).isEqualTo(2);
        verify(embedEventMention).execute(MENTION_ID);
        verify(retrieveCandidateMentions, times(2)).execute(embedding.identity(), EventType.ACQUISITION);
        verify(groupCandidateEvents, times(2)).execute(retrieval);
        verify(canonicalSnapshotReader, times(2)).findAllById(any());
        verify(resolutionWriter, times(2)).write(any());
    }

    @Test
    void retriesAfterConcurrentAssignmentSnapshotChange() {
        var embedding = embedding();
        var retrieval = retrieval(embedding.identity(), List.of());
        var snapshot = snapshot(embedding.identity(), List.of(), List.of());
        when(mentionReader.findById(MENTION_ID)).thenReturn(Optional.of(persisted(EventModality.OCCURRED)));
        when(embedEventMention.execute(MENTION_ID)).thenReturn(embedding);
        when(retrieveCandidateMentions.execute(embedding.identity(), EventType.ACQUISITION))
                .thenReturn(retrieval);
        when(groupCandidateEvents.execute(retrieval))
                .thenThrow(new InconsistentAssignmentSnapshotException(EVENT_ID))
                .thenReturn(snapshot);
        when(resolutionWriter.write(any())).thenReturn(createdResult());

        var result = useCase.execute(command(acquisitionIdentities()));

        assertThat(result.decision().orElseThrow().outcome()).isEqualTo(EventResolutionOutcome.CREATE_NEW);
        assertThat(result.attempts()).isEqualTo(2);
        verify(embedEventMention).execute(MENTION_ID);
        verify(retrieveCandidateMentions, times(2)).execute(embedding.identity(), EventType.ACQUISITION);
        verify(groupCandidateEvents, times(2)).execute(retrieval);
        verify(resolutionWriter).write(any());
    }

    @Test
    void doesNotConvertRetrievalFailureIntoCreateNew() {
        var embedding = embedding();
        when(mentionReader.findById(MENTION_ID)).thenReturn(Optional.of(persisted(EventModality.OCCURRED)));
        when(embedEventMention.execute(MENTION_ID)).thenReturn(embedding);
        when(retrieveCandidateMentions.execute(embedding.identity(), EventType.ACQUISITION))
                .thenThrow(new IllegalStateException("retrieval unavailable"));

        assertThatExceptionOfType(IllegalStateException.class)
                .isThrownBy(() -> useCase.execute(command(acquisitionIdentities())))
                .withMessage("retrieval unavailable");
        verify(resolutionWriter, never()).write(any());
    }

    private EventResolutionWriteCommand captureWriteCommand() {
        return captureWriteCommands().getLast();
    }

    private List<EventResolutionWriteCommand> captureWriteCommands() {
        var captor = ArgumentCaptor.forClass(EventResolutionWriteCommand.class);
        verify(resolutionWriter, Mockito.atLeastOnce()).write(captor.capture());
        return captor.getAllValues();
    }

    private static ResolveEventMentionCommand command(ConfirmedIdentityFacts identities) {
        return new ResolveEventMentionCommand(MENTION_ID, "resolution-processing-v1", identities);
    }

    private static PersistedEventMention persisted(EventModality modality) {
        var articleId = id(10);
        var hash = "a".repeat(64);
        var text = "Acme acquired Beta on 2026-10-24.";
        var evidence = new EvidenceReference(articleId, hash, 0, text.length(), text);
        return new PersistedEventMention(
                MENTION_ID,
                id(11),
                new EventMention(
                        articleId,
                        hash,
                        EventType.ACQUISITION,
                        "Acme acquired Beta.",
                        modality,
                        null,
                        List.of(),
                        new MentionedTime(
                                "2026-10-24", EventTimeKind.EXACT, TimeGranularity.DAY, "2026-10-24", null, evidence),
                        List.of(evidence)));
    }

    private static ConfirmedIdentityFacts emptyIdentities() {
        return new ConfirmedIdentityFacts("identity-resolution-v1", Map.of(), Set.of());
    }

    private static ConfirmedIdentityFacts acquisitionIdentities() {
        return new ConfirmedIdentityFacts(
                "identity-resolution-v1",
                Map.of(EventArgumentRole.BUYER, Set.of(BUYER_ID), EventArgumentRole.TARGET, Set.of(TARGET_ID)),
                Set.of());
    }

    private static EventMentionEmbedding embedding() {
        return new EventMentionEmbedding(
                id(20),
                new EventMentionEmbeddingIdentity(
                        MENTION_ID,
                        1,
                        "representation-v1",
                        "b".repeat(64),
                        "test-provider",
                        "test-model",
                        "test-model-v1"),
                "type: ACQUISITION",
                List.of(1.0F, 0.0F));
    }

    private static CandidateMentionRetrievalResult retrieval(
            EventMentionEmbeddingIdentity identity, List<RetrievedMentionCandidate> hits) {
        return new CandidateMentionRetrievalResult(identity, EventType.ACQUISITION, retrievalPolicy(), hits);
    }

    private static CandidateRetrievalSnapshot snapshot(
            EventMentionEmbeddingIdentity identity,
            List<RetrievedMentionCandidate> hits,
            List<CandidateEvent> candidates) {
        return new CandidateRetrievalSnapshot(
                identity, EventType.ACQUISITION, retrievalPolicy(), hits, candidates, List.of());
    }

    private static CandidateRetrievalPolicy retrievalPolicy() {
        return new CandidateRetrievalPolicy(CandidateRetrievalPolicy.VERSION, 10, 100, 0.70);
    }

    private static EventResolutionWriteResult deferredResult() {
        return new EventResolutionWriteResult(
                id(30),
                EventResolutionOutcome.DEFER_AMBIGUOUS,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                false);
    }

    private static EventResolutionWriteResult createdResult() {
        return new EventResolutionWriteResult(
                id(31),
                EventResolutionOutcome.CREATE_NEW,
                Optional.of(id(32)),
                Optional.of(id(33)),
                Optional.of(1L),
                false);
    }

    private static EventResolutionWriteResult attachedResult() {
        return new EventResolutionWriteResult(
                id(34),
                EventResolutionOutcome.ATTACH_EXISTING,
                Optional.of(EVENT_ID),
                Optional.of(id(35)),
                Optional.of(2L),
                false);
    }

    private static UUID id(long value) {
        return new UUID(0, value);
    }
}
