package dev.vlfors.chainnews.events.internal.application.resolution;

import dev.vlfors.chainnews.events.internal.application.embedding.EmbedEventMention;
import dev.vlfors.chainnews.events.internal.application.embedding.EmbeddingUnavailableException;
import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbeddingIdentity;
import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionNotFoundException;
import dev.vlfors.chainnews.events.internal.application.embedding.PersistedEventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionProgressionPolicy;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionDisposition;
import dev.vlfors.chainnews.events.internal.application.extraction.ProgressionDecision;
import dev.vlfors.chainnews.events.internal.application.port.CanonicalEventSnapshotReader;
import dev.vlfors.chainnews.events.internal.application.port.EventResolutionWriter;
import dev.vlfors.chainnews.events.internal.application.port.PersistedEventMentionReader;
import dev.vlfors.chainnews.events.internal.application.port.ProgressionDecisionStore;
import dev.vlfors.chainnews.events.internal.application.port.ResolutionRetrievalRetries;
import dev.vlfors.chainnews.events.internal.application.port.ResolutionRetrievalTelemetry;
import dev.vlfors.chainnews.events.internal.application.resolution.aggregation.CanonicalConstraintAggregator;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.EventResolutionDecision;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.EventResolutionOutcome;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionPolicy;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateEvent;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateMentionRetrievalResult;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateRetrievalException;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateRetrievalSnapshot;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.SourceEmbeddingNotFoundException;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.GroupCandidateEvents;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.InconsistentAssignmentSnapshotException;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.RetrieveCandidateMentions;
import dev.vlfors.chainnews.events.internal.application.resolution.time.EventTimeNormalizer;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEventEvaluation;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEventVerifier;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.CanonicalEventSnapshot;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.EventLifecycleStatus;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.MentionResolutionFacts;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.StaleCandidateSnapshotException;
import dev.vlfors.chainnews.events.internal.application.resolution.write.CanonicalEventDraft;
import dev.vlfors.chainnews.events.internal.application.resolution.write.EventResolutionWriteCommand;
import dev.vlfors.chainnews.events.internal.application.resolution.write.EventResolutionWriteResult;
import dev.vlfors.chainnews.events.internal.application.resolution.write.StaleEventMembershipException;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * End-to-end application orchestration for one persisted EventMention.
 *
 * <p>Programming errors propagate. Optimistic concurrency conflicts are repeated
 * within {@code maxSnapshotAttempts}. A transient embedding or retrieval failure
 * on a mention that is already unresolved is stored as a retryable defer without
 * a snapshot and is never turned into {@code CREATE_NEW}.</p>
 */
public final class ResolveEventMention {

    public static final String CANONICAL_CONSTRAINTS_VERSION = CanonicalConstraintAggregator.CONSTRAINTS_SCHEMA_VERSION;
    public static final int DEFAULT_MAX_SNAPSHOT_ATTEMPTS = 3;

    private final PersistedEventMentionReader mentionReader;
    private final EventMentionProgressionPolicy progressionPolicy;
    private final ProgressionDecisionStore progressionDecisions;
    private final EventTimeNormalizer timeNormalizer;
    private final EmbedEventMention embedEventMention;
    private final RetrieveCandidateMentions retrieveCandidateMentions;
    private final GroupCandidateEvents groupCandidateEvents;
    private final CanonicalEventSnapshotReader canonicalSnapshotReader;
    private final CandidateEventVerifier candidateVerifier;
    private final ResolutionDecisionPolicy decisionPolicy;
    private final EventResolutionWriter resolutionWriter;
    private final ResolutionRetrievalRetries retrievalRetries;
    private final ResolutionRetrievalTelemetry retrievalTelemetry;
    private final int maxSnapshotAttempts;

    public ResolveEventMention(
            PersistedEventMentionReader mentionReader,
            EventMentionProgressionPolicy progressionPolicy,
            ProgressionDecisionStore progressionDecisions,
            EventTimeNormalizer timeNormalizer,
            EmbedEventMention embedEventMention,
            RetrieveCandidateMentions retrieveCandidateMentions,
            GroupCandidateEvents groupCandidateEvents,
            CanonicalEventSnapshotReader canonicalSnapshotReader,
            CandidateEventVerifier candidateVerifier,
            ResolutionDecisionPolicy decisionPolicy,
            EventResolutionWriter resolutionWriter) {
        this(
                mentionReader,
                progressionPolicy,
                progressionDecisions,
                timeNormalizer,
                embedEventMention,
                retrieveCandidateMentions,
                groupCandidateEvents,
                canonicalSnapshotReader,
                candidateVerifier,
                decisionPolicy,
                resolutionWriter,
                DEFAULT_MAX_SNAPSHOT_ATTEMPTS,
                ResolutionRetrievalRetries.NONE,
                ResolutionRetrievalTelemetry.NONE);
    }

    public ResolveEventMention(
            PersistedEventMentionReader mentionReader,
            EventMentionProgressionPolicy progressionPolicy,
            ProgressionDecisionStore progressionDecisions,
            EventTimeNormalizer timeNormalizer,
            EmbedEventMention embedEventMention,
            RetrieveCandidateMentions retrieveCandidateMentions,
            GroupCandidateEvents groupCandidateEvents,
            CanonicalEventSnapshotReader canonicalSnapshotReader,
            CandidateEventVerifier candidateVerifier,
            ResolutionDecisionPolicy decisionPolicy,
            EventResolutionWriter resolutionWriter,
            ResolutionRetrievalRetries retrievalRetries,
            ResolutionRetrievalTelemetry retrievalTelemetry) {
        this(
                mentionReader,
                progressionPolicy,
                progressionDecisions,
                timeNormalizer,
                embedEventMention,
                retrieveCandidateMentions,
                groupCandidateEvents,
                canonicalSnapshotReader,
                candidateVerifier,
                decisionPolicy,
                resolutionWriter,
                DEFAULT_MAX_SNAPSHOT_ATTEMPTS,
                retrievalRetries,
                retrievalTelemetry);
    }

    ResolveEventMention(
            PersistedEventMentionReader mentionReader,
            EventMentionProgressionPolicy progressionPolicy,
            ProgressionDecisionStore progressionDecisions,
            EventTimeNormalizer timeNormalizer,
            EmbedEventMention embedEventMention,
            RetrieveCandidateMentions retrieveCandidateMentions,
            GroupCandidateEvents groupCandidateEvents,
            CanonicalEventSnapshotReader canonicalSnapshotReader,
            CandidateEventVerifier candidateVerifier,
            ResolutionDecisionPolicy decisionPolicy,
            EventResolutionWriter resolutionWriter,
            int maxSnapshotAttempts) {
        this(
                mentionReader,
                progressionPolicy,
                progressionDecisions,
                timeNormalizer,
                embedEventMention,
                retrieveCandidateMentions,
                groupCandidateEvents,
                canonicalSnapshotReader,
                candidateVerifier,
                decisionPolicy,
                resolutionWriter,
                maxSnapshotAttempts,
                ResolutionRetrievalRetries.NONE,
                ResolutionRetrievalTelemetry.NONE);
    }

    ResolveEventMention(
            PersistedEventMentionReader mentionReader,
            EventMentionProgressionPolicy progressionPolicy,
            ProgressionDecisionStore progressionDecisions,
            EventTimeNormalizer timeNormalizer,
            EmbedEventMention embedEventMention,
            RetrieveCandidateMentions retrieveCandidateMentions,
            GroupCandidateEvents groupCandidateEvents,
            CanonicalEventSnapshotReader canonicalSnapshotReader,
            CandidateEventVerifier candidateVerifier,
            ResolutionDecisionPolicy decisionPolicy,
            EventResolutionWriter resolutionWriter,
            int maxSnapshotAttempts,
            ResolutionRetrievalRetries retrievalRetries,
            ResolutionRetrievalTelemetry retrievalTelemetry) {
        this.mentionReader = require(mentionReader, "mentionReader");
        this.progressionPolicy = require(progressionPolicy, "progressionPolicy");
        this.progressionDecisions = require(progressionDecisions, "progressionDecisions");
        this.timeNormalizer = require(timeNormalizer, "timeNormalizer");
        this.embedEventMention = require(embedEventMention, "embedEventMention");
        this.retrieveCandidateMentions = require(retrieveCandidateMentions, "retrieveCandidateMentions");
        this.groupCandidateEvents = require(groupCandidateEvents, "groupCandidateEvents");
        this.canonicalSnapshotReader = require(canonicalSnapshotReader, "canonicalSnapshotReader");
        this.candidateVerifier = require(candidateVerifier, "candidateVerifier");
        this.decisionPolicy = require(decisionPolicy, "decisionPolicy");
        this.resolutionWriter = require(resolutionWriter, "resolutionWriter");
        this.retrievalRetries = require(retrievalRetries, "retrievalRetries");
        this.retrievalTelemetry = require(retrievalTelemetry, "retrievalTelemetry");
        if (maxSnapshotAttempts <= 0) {
            throw new IllegalArgumentException("maxSnapshotAttempts must be positive");
        }
        this.maxSnapshotAttempts = maxSnapshotAttempts;
    }

    public ResolveEventMentionResult execute(ResolveEventMentionCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        var requestedMentionId = command.mentionId();
        var persistedMention = mentionReader
                .findById(requestedMentionId)
                .orElseThrow(() -> new EventMentionNotFoundException(requestedMentionId));
        command = command.withProcessingVersion(
                command.processingVersion() + "|c" + persistedMention.classificationVersion());
        var progression = progressionPolicy.evaluate(persistedMention.mention());
        progressionDecisions.record(command.mentionId(), progression);
        if (progression.disposition() == MentionDisposition.RETAIN_ONLY) {
            return ResolveEventMentionResult.retained(command.mentionId(), progression);
        }

        var sourceFacts = factsFor(persistedMention, command.confirmedIdentities());
        var eligibilityDecision = decisionPolicy.decide(sourceFacts, List.of(), command.activeConcurrentBacklog());
        if (eligibilityDecision.outcome() == EventResolutionOutcome.DEFER_AMBIGUOUS) {
            var snapshot = Optional.<CandidateRetrievalSnapshot>empty();
            var evaluations = List.<CandidateEventEvaluation>of();
            if (eligibilityDecision.reason() == ResolutionDecisionReason.MISSING_REQUIRED_IDENTITIES) {
                retrievalTelemetry.attempted();
                try {
                    var retrieved = retrieveUnresolvedCandidates(command, sourceFacts);
                    snapshot = Optional.of(retrieved.snapshot());
                    evaluations = retrieved.evaluations();
                    eligibilityDecision = decisionPolicy.decideIncompleteIdentityAfterRetrieval(
                            sourceFacts, evaluations, command.activeConcurrentBacklog());
                    retrievalTelemetry.succeeded();
                    retrievalRetries.resolved(command.mentionId());
                } catch (CandidateRetrievalException
                        | SourceEmbeddingNotFoundException
                        | EmbeddingUnavailableException failure) {
                    var schedule = retrievalRetries.failed(
                            command.mentionId(),
                            command.processingVersion(),
                            failure.getClass().getSimpleName());
                    var technical = schedule.exhausted()
                            ? ResolutionDecisionReason.RETRIEVAL_EXHAUSTED
                            : ResolutionDecisionReason.RETRIEVAL_UNAVAILABLE;
                    if (schedule.exhausted()) {
                        retrievalTelemetry.exhausted();
                    } else {
                        retrievalTelemetry.retryableFailed();
                    }
                    eligibilityDecision = new EventResolutionDecision(
                            EventResolutionOutcome.DEFER_AMBIGUOUS,
                            Optional.empty(),
                            technical,
                            eligibilityDecision.policyVersion());
                    snapshot = Optional.empty();
                    evaluations = List.of();
                }
            }
            var persistedResult = write(command, sourceFacts, snapshot, evaluations, eligibilityDecision);
            return ResolveEventMentionResult.resolved(
                    command.mentionId(), progression, eligibilityDecision, persistedResult, 1);
        }

        var embedding = embedEventMention.execute(command.mentionId());
        return resolveFromSnapshot(command, progression, sourceFacts, embedding.identity());
    }

    /**
     * Repeats snapshot concurrency conflicts, including a stale membership found
     * while verifying the grouped candidates. A transient provider or retrieval
     * failure leaves the loop immediately so the caller can schedule a backoff.
     */
    private UnresolvedRetrieval retrieveUnresolvedCandidates(
            ResolveEventMentionCommand command, MentionResolutionFacts sourceFacts) {
        RuntimeException concurrency = null;
        for (var attempt = 1; attempt <= maxSnapshotAttempts; attempt++) {
            try {
                var embedding = Objects.requireNonNull(embedEventMention.execute(command.mentionId()), "embedding");
                var retrieval = Objects.requireNonNull(retrieve(embedding.identity(), sourceFacts), "retrieval");
                var grouped = Objects.requireNonNull(groupCandidateEvents.execute(retrieval), "snapshot");
                return new UnresolvedRetrieval(grouped, verifyCandidates(sourceFacts, grouped));
            } catch (StaleCandidateSnapshotException
                    | StaleEventMembershipException
                    | InconsistentAssignmentSnapshotException failure) {
                concurrency = failure;
            }
        }
        throw concurrency == null ? new IllegalStateException("Snapshot attempt loop exhausted") : concurrency;
    }

    private record UnresolvedRetrieval(
            CandidateRetrievalSnapshot snapshot, List<CandidateEventEvaluation> evaluations) {}

    private ResolveEventMentionResult resolveFromSnapshot(
            ResolveEventMentionCommand command,
            ProgressionDecision progression,
            MentionResolutionFacts sourceFacts,
            EventMentionEmbeddingIdentity embeddingIdentity) {
        for (var attempt = 1; attempt <= maxSnapshotAttempts; attempt++) {
            try {
                var retrieval = retrieve(embeddingIdentity, sourceFacts);
                var candidateSnapshot = groupCandidateEvents.execute(retrieval);
                var evaluations = verifyCandidates(sourceFacts, candidateSnapshot);
                var decision = decisionPolicy.decide(sourceFacts, evaluations, command.activeConcurrentBacklog());
                var persistedResult =
                        write(command, sourceFacts, Optional.of(candidateSnapshot), evaluations, decision);
                return ResolveEventMentionResult.resolved(
                        command.mentionId(), progression, decision, persistedResult, attempt);
            } catch (StaleCandidateSnapshotException
                    | StaleEventMembershipException
                    | InconsistentAssignmentSnapshotException exception) {
                if (attempt == maxSnapshotAttempts) {
                    throw exception;
                }
            }
        }
        throw new IllegalStateException("Snapshot attempt loop exhausted");
    }

    /**
     * REL-66: the Events of mentions similar to this one (the same retrieval as resolution), for reconciliation.
     */
    public List<UUID> neighbourEventIds(UUID mentionId) {
        return neighbourState(mentionId).eventIds();
    }

    /** Material retrieval state used to retry a retained unresolved mention only after its candidates change. */
    public NeighbourState neighbourState(UUID mentionId) {
        var persistedMention =
                mentionReader.findById(mentionId).orElseThrow(() -> new EventMentionNotFoundException(mentionId));
        var embedding = embedEventMention.execute(mentionId);
        var facts = factsFor(persistedMention, new ConfirmedIdentityFacts("neighbour-state-v1", Map.of(), Set.of()));
        var retrieval = retrieve(embedding.identity(), facts);
        var snapshot = groupCandidateEvents.execute(retrieval);
        var candidates = snapshot.candidateEvents().stream()
                .sorted(Comparator.comparing(item -> item.eventId().toString()))
                .toList();
        var canonical = new StringBuilder("event-neighbour-state-v1|")
                .append(
                        snapshot.sourceEventType() == null
                                ? snapshot.classificationState() + ':' + snapshot.rawTypeLabel()
                                : snapshot.sourceEventType().name());
        for (var candidate : candidates) {
            canonical.append('|').append(candidate.eventId()).append(':').append(candidate.eventMembershipVersion());
            candidate.supportingMentions().stream()
                    .sorted(Comparator.comparing(item -> item.mentionId().toString()))
                    .forEach(item -> canonical
                            .append(':')
                            .append(item.mentionId())
                            .append('@')
                            .append(item.assignmentVersion()));
        }
        snapshot.unassignedHits().stream()
                .map(item -> item.mentionId().toString())
                .sorted()
                .forEach(id -> canonical.append("|unassigned:").append(id));
        var fingerprint = UUID.nameUUIDFromBytes(canonical.toString().getBytes(StandardCharsets.UTF_8))
                .toString();
        return new NeighbourState(
                candidates.stream().map(CandidateEvent::eventId).toList(), fingerprint);
    }

    public record NeighbourState(List<UUID> eventIds, String fingerprint) {
        public NeighbourState {
            eventIds = List.copyOf(eventIds);
            Objects.requireNonNull(fingerprint, "fingerprint must not be null");
        }
    }

    /**
     * REL-66: re-resolves an already assigned mention against the Events that exist now, without its own Event.
     * Only a move to another Event is written ({@code ATTACH_EXISTING}); otherwise nothing changes, so
     * reconciliation never creates Events and never defers an assigned mention.
     */
    public Optional<EventResolutionWriteResult> reconcile(ResolveEventMentionCommand command, UUID ownEventId) {
        Objects.requireNonNull(command, "command must not be null");
        Objects.requireNonNull(ownEventId, "ownEventId must not be null");
        var persistedMention = mentionReader
                .findById(command.mentionId())
                .orElseThrow(() -> new EventMentionNotFoundException(command.mentionId()));
        var sourceFacts = factsFor(persistedMention, command.confirmedIdentities());
        var embedding = embedEventMention.execute(command.mentionId());
        var retrieval = retrieve(embedding.identity(), sourceFacts);
        var candidateSnapshot = groupCandidateEvents.execute(retrieval);
        var evaluations = verifyCandidates(sourceFacts, candidateSnapshot).stream()
                .filter(evaluation -> !evaluation.eventId().equals(ownEventId))
                .toList();
        var decision = decisionPolicy.decide(sourceFacts, evaluations, false);
        if (decision.reason() == ResolutionDecisionReason.MISSING_REQUIRED_IDENTITIES) {
            decision = decisionPolicy.decideIncompleteIdentityAfterRetrieval(sourceFacts, evaluations, false);
        }
        if (decision.outcome() != EventResolutionOutcome.ATTACH_EXISTING) {
            return Optional.empty();
        }
        return Optional.of(write(command, sourceFacts, Optional.of(candidateSnapshot), evaluations, decision));
    }

    private MentionResolutionFacts factsFor(PersistedEventMention persistedMention, ConfirmedIdentityFacts identities) {
        var mention = persistedMention.mention();
        return new MentionResolutionFacts(
                mention.type(),
                timeNormalizer.normalize(mention.time(), mention.modality(), persistedMention.publication()),
                identities,
                EventLifecycleStatus.from(mention.modality()),
                persistedMention.restatedCause(),
                mention.rawTypeLabel(),
                persistedMention.classificationState(),
                persistedMention.classificationVersion(),
                contentGrounded(persistedMention));
    }

    private List<CandidateEventEvaluation> verifyCandidates(
            MentionResolutionFacts sourceFacts, CandidateRetrievalSnapshot candidateSnapshot) {
        var candidates = candidateSnapshot.candidateEvents();
        if (candidates.isEmpty()) {
            return List.of();
        }
        var snapshots = Objects.requireNonNull(
                canonicalSnapshotReader.findAllById(eventIds(candidates)),
                "canonicalSnapshotReader result must not be null");
        return candidates.stream()
                .map(candidate -> candidateVerifier.verify(
                        sourceFacts, candidate, requireSnapshot(snapshots, candidate.eventId())))
                .toList();
    }

    private static boolean contentGrounded(PersistedEventMention persistedMention) {
        // A non-negated relation claim is persisted only with source evidence for both endpoints.
        // Treat its recovered cause as grounded even when it already has a mapped ontology type;
        // OpenEventContentGroundingPolicy intentionally covers unclassified mentions only.
        return persistedMention.restatedCause() || OpenEventContentGroundingPolicy.grounded(persistedMention.mention());
    }

    private CandidateMentionRetrievalResult retrieve(
            EventMentionEmbeddingIdentity identity, MentionResolutionFacts facts) {
        if (facts.eventType() == null) return retrieveCandidateMentions.execute(identity, facts);
        var typed = retrieveCandidateMentions.execute(identity, facts.eventType());
        return new CandidateMentionRetrievalResult(
                typed.sourceIdentity(),
                typed.sourceEventType(),
                typed.policy(),
                typed.hits(),
                facts.rawTypeLabel(),
                facts.classificationState(),
                facts.classificationVersion());
    }

    private EventResolutionWriteResult write(
            ResolveEventMentionCommand command,
            MentionResolutionFacts sourceFacts,
            Optional<CandidateRetrievalSnapshot> candidateSnapshot,
            List<CandidateEventEvaluation> evaluations,
            EventResolutionDecision decision) {
        var newEvent = decision.outcome() == EventResolutionOutcome.CREATE_NEW
                ? Optional.of(new CanonicalEventDraft(
                        UUID.randomUUID(),
                        sourceFacts.eventType(),
                        sourceFacts.time(),
                        sourceFacts.identities(),
                        sourceFacts.lifecycle(),
                        CANONICAL_CONSTRAINTS_VERSION,
                        sourceFacts.rawTypeLabel(),
                        sourceFacts.classificationState(),
                        sourceFacts.classificationVersion()))
                : Optional.<CanonicalEventDraft>empty();
        return resolutionWriter.write(new EventResolutionWriteCommand(
                UUID.randomUUID(),
                command.mentionId(),
                command.processingVersion(),
                sourceFacts,
                candidateSnapshot,
                evaluations,
                command.activeConcurrentBacklog(),
                decision,
                newEvent,
                command.correlationId(),
                command.causationId()));
    }

    private static Collection<UUID> eventIds(List<CandidateEvent> candidates) {
        return candidates.stream().map(CandidateEvent::eventId).toList();
    }

    private static CanonicalEventSnapshot requireSnapshot(Map<UUID, CanonicalEventSnapshot> snapshots, UUID eventId) {
        var snapshot = snapshots.get(eventId);
        if (snapshot == null) {
            throw new CanonicalEventSnapshotNotFoundException(eventId);
        }
        return snapshot;
    }

    private static <T> T require(T value, String name) {
        return Objects.requireNonNull(value, name + " must not be null");
    }
}
