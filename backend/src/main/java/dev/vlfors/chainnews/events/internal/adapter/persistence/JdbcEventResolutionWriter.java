package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.application.port.EventResolutionWriter;
import dev.vlfors.chainnews.events.assignments.EventAssignmentState;
import dev.vlfors.chainnews.events.internal.application.assignment.MentionAssignmentChange;
import dev.vlfors.chainnews.events.internal.application.reconciliation.EventMembershipReassignmentPage;
import dev.vlfors.chainnews.events.internal.application.port.MentionAssignmentLedger;
import dev.vlfors.chainnews.events.internal.application.port.PropositionBindingLedger;
import dev.vlfors.chainnews.events.internal.application.event.CanonicalEventChanged;
import dev.vlfors.chainnews.events.internal.application.port.CanonicalEventChangePublisher;
import dev.vlfors.chainnews.events.internal.application.port.EventRelationClaimLinkRefresher;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.resolution.aggregation.CanonicalConstraintAggregation;
import dev.vlfors.chainnews.events.internal.application.resolution.aggregation.CanonicalConstraintAggregator;
import dev.vlfors.chainnews.events.internal.application.resolution.aggregation.CanonicalConstraintConflict;
import dev.vlfors.chainnews.events.internal.application.resolution.EventTypeResolutionPolicy;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.EventResolutionOutcome;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionReason;
import dev.vlfors.chainnews.events.internal.application.resolution.time.NormalizedEventTime;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.EventLifecycleStatus;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.MentionResolutionFacts;
import dev.vlfors.chainnews.events.internal.application.resolution.write.CanonicalEventDraft;
import dev.vlfors.chainnews.events.internal.application.resolution.write.EventResolutionWriteCommand;
import dev.vlfors.chainnews.events.internal.application.resolution.write.EventResolutionWriteResult;
import dev.vlfors.chainnews.events.internal.application.resolution.write.ResolutionReplayConflictException;
import dev.vlfors.chainnews.events.internal.application.resolution.write.StaleEventMembershipException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.sql.Types;
import java.time.Clock;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/** PostgreSQL transaction boundary for all three resolution outcomes. */
@Repository
class JdbcEventResolutionWriter implements EventResolutionWriter {

    private static final EventTypeResolutionPolicy EVENT_TYPE_POLICY = new EventTypeResolutionPolicy();

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final CanonicalConstraintAggregator constraintAggregator;
    private final CanonicalEventChangePublisher eventChangePublisher;
    private final Clock clock;
    private final EventRelationClaimLinkRefresher relationClaimLinks;
    private final MentionAssignmentLedger assignmentLedger;
    private final PropositionBindingLedger propositionBindings;

    JdbcEventResolutionWriter(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            CanonicalConstraintAggregator constraintAggregator,
            CanonicalEventChangePublisher eventChangePublisher,
            Clock clock,
            EventRelationClaimLinkRefresher relationClaimLinks,
            MentionAssignmentLedger assignmentLedger,
            PropositionBindingLedger propositionBindings) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.constraintAggregator = constraintAggregator;
        this.eventChangePublisher = eventChangePublisher;
        this.clock = clock;
        this.relationClaimLinks = relationClaimLinks;
        this.assignmentLedger = assignmentLedger;
        this.propositionBindings = propositionBindings;
    }

    @Override
    @Transactional
    public EventResolutionWriteResult write(EventResolutionWriteCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        lockMention(command.mentionId());

        var existing = findExisting(command);
        if (existing.isPresent()) {
            var stored = existing.orElseThrow();
            if (retryable(stored.reason())
                    && command.candidateSnapshot().isPresent()
                    && command.decision().outcome() == EventResolutionOutcome.DEFER_AMBIGUOUS
                    && command.decision().selectedEventId().isEmpty()) {
                return completeRetryableDecision(stored, command);
            }
            if (retryable(stored.reason())
                    && command.decision().reason() == ResolutionDecisionReason.RETRIEVAL_EXHAUSTED) {
                return exhaustRetryableDecision(stored, command);
            }
            return stored.asReplay(command);
        }
        if (superseded(command.mentionId())) {
            // A late resolution of a replaced run must not re-attach its mention; nothing is recorded.
            detach(List.of(command.mentionId()), command.correlationId());
            recordAssignment(
                    command.mentionId(),
                    EventAssignmentState.UNASSIGNED,
                    Optional.empty(),
                    "SOURCE_RUN_SUPERSEDED",
                    command.processingVersion(),
                    command.correlationId(),
                    command.causationId());
            return new EventResolutionWriteResult(
                    command.requestedDecisionId(),
                    EventResolutionOutcome.DEFER_AMBIGUOUS,
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty(),
                    false);
        }
        var activeAssignment = findActiveAssignment(command.mentionId());

        var result = switch (command.decision().outcome()) {
            case ATTACH_EXISTING -> attach(command, activeAssignment);
            case CREATE_NEW -> create(command, activeAssignment);
            case DEFER_AMBIGUOUS -> defer(command, activeAssignment);
        };
        var affectedEvents = new HashSet<UUID>();
        activeAssignment.ifPresent(assignment -> affectedEvents.add(assignment.eventId()));
        result.resolvedEventId().ifPresent(affectedEvents::add);
        var reason = command.decision().reason();
        var state = result.resolvedEventId().isPresent()
                ? EventAssignmentState.ASSIGNED
                : reason == ResolutionDecisionReason.RETRIEVAL_EXHAUSTED
                        ? EventAssignmentState.TECHNICAL_BLOCKED
                        : EventAssignmentState.UNASSIGNED;
        // The derived proposition/pending projections must observe the same current versioned assignment and
        // binding that this transaction publishes. Refreshing them first can incorrectly retire an equivalent
        // MENTION-to-EVENT promotion and let the legacy path schedule the same logical analysis again.
        recordAssignment(
                command.mentionId(),
                state,
                result.resolvedEventId(),
                reason.name(),
                command.decision().policyVersion(),
                command.correlationId(),
                command.causationId());
        if (reason != ResolutionDecisionReason.RETRIEVAL_UNAVAILABLE
                && reason != ResolutionDecisionReason.RETRIEVAL_EXHAUSTED) {
            relationClaimLinks.refreshAfterResolution(
                    command.mentionId(), affectedEvents, command.correlationId(), command.causationId());
        }
        return result;
    }

    private EventResolutionWriteResult completeRetryableDecision(
            PersistedDecision stored, EventResolutionWriteCommand command) {
        var updated = jdbcClient
                .sql("""
                        UPDATE event_resolution_decisions
                        SET reason = :reason,
                            resolution_policy_version = :policyVersion,
                            candidate_snapshot = CAST(:candidateSnapshot AS JSONB),
                            verification_results = CAST(:verificationResults AS JSONB)
                        WHERE id = :id
                          AND outcome = 'DEFER_AMBIGUOUS'
                          AND reason IN ('RETRIEVAL_UNAVAILABLE', 'RETRIEVAL_EXHAUSTED')
                        """)
                .param("id", stored.decisionId())
                .param("reason", command.decision().reason().name())
                .param("policyVersion", command.decision().policyVersion())
                .param("candidateSnapshot", json(command.candidateSnapshot().orElseThrow()))
                .param("verificationResults", json(command.evaluations()))
                .update();
        if (updated != 1) {
            throw new IllegalStateException("Retryable resolution decision was not updated: " + stored.decisionId());
        }
        relationClaimLinks.refreshAfterResolution(
                command.mentionId(), new HashSet<>(), command.correlationId(), command.causationId());
        return new EventResolutionWriteResult(
                stored.decisionId(),
                EventResolutionOutcome.DEFER_AMBIGUOUS,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                false);
    }

    private EventResolutionWriteResult exhaustRetryableDecision(
            PersistedDecision stored, EventResolutionWriteCommand command) {
        jdbcClient
                .sql("""
                        UPDATE event_resolution_decisions
                        SET reason = :reason
                        WHERE id = :id
                          AND outcome = 'DEFER_AMBIGUOUS'
                        """)
                .param("id", stored.decisionId())
                .param("reason", ResolutionDecisionReason.RETRIEVAL_EXHAUSTED.name())
                .update();
        recordAssignment(
                command.mentionId(),
                EventAssignmentState.TECHNICAL_BLOCKED,
                Optional.empty(),
                ResolutionDecisionReason.RETRIEVAL_EXHAUSTED.name(),
                command.decision().policyVersion(),
                command.correlationId(),
                command.causationId());
        return new EventResolutionWriteResult(
                stored.decisionId(),
                EventResolutionOutcome.DEFER_AMBIGUOUS,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                false);
    }

    private static boolean retryable(String reason) {
        return ResolutionDecisionReason.RETRIEVAL_UNAVAILABLE.name().equals(reason)
                || ResolutionDecisionReason.RETRIEVAL_EXHAUSTED.name().equals(reason);
    }

    @Override
    @Transactional
    public int detachRun(UUID supersededRunId, UUID correlationId) {
        Objects.requireNonNull(supersededRunId, "supersededRunId must not be null");
        return detach(
                jdbcClient
                        .sql("""
                        SELECT assignment.mention_id
                        FROM event_mention_assignments assignment
                        JOIN event_mentions mention ON mention.id = assignment.mention_id
                        WHERE assignment.active AND mention.extraction_run_id = :runId
                        """)
                        .param("runId", supersededRunId)
                        .query(UUID.class)
                        .list(),
                correlationId);
    }

    @Override
    @Transactional
    public int detachSupersededMentions(int limit, UUID correlationId) {
        return detach(
                jdbcClient.sql("""
                        SELECT assignment.mention_id
                        FROM event_mention_assignments assignment
                        JOIN event_mentions mention ON mention.id = assignment.mention_id
                        WHERE assignment.active
                          AND EXISTS (
                              SELECT 1 FROM event_extraction_run_supersessions supersession
                              WHERE supersession.superseded_run_id = mention.extraction_run_id
                          )
                        ORDER BY assignment.mention_id
                        LIMIT :limit
                        """).param("limit", limit).query(UUID.class).list(), correlationId);
    }

    @Override
    @Transactional
    public int reassign(EventMembershipReassignmentPage page) {
        Objects.requireNonNull(page, "page must not be null");
        assertCurrentReconciliationPage(page);
        var ordered = page.moves().stream()
                .sorted(Comparator.comparing(move -> move.mentionId().toString()))
                .toList();
        ordered.forEach(move -> lockMention(move.mentionId()));
        var allEvents = new TreeSet<UUID>();
        page.moves().forEach(move -> {
            allEvents.add(move.fromEventId());
            allEvents.add(move.toEventId());
        });
        lockEvents(allEvents);

        var changed = 0;
        var affectedEvents = new TreeSet<UUID>();
        for (var move : ordered) {
            var active = findActiveAssignment(move.mentionId());
            if (active.isPresent() && active.orElseThrow().eventId().equals(move.toEventId())) continue;
            if (active.isEmpty() || !active.orElseThrow().eventId().equals(move.fromEventId())) {
                throw new IllegalStateException("stale reconciliation move for mention " + move.mentionId());
            }
            supersedeAssignment(active.orElseThrow());
            insertAssignment(move.mentionId(), move.toEventId(), page.policyVersion());
            recordAssignment(
                    move.mentionId(),
                    EventAssignmentState.ASSIGNED,
                    Optional.of(move.toEventId()),
                    page.reasonCode(),
                    page.policyVersion(),
                    page.correlationId(),
                    page.causationId());
            affectedEvents.add(move.fromEventId());
            affectedEvents.add(move.toEventId());
            changed++;
        }
        for (var eventId : affectedEvents) {
            var version = incrementMembershipVersion(eventId);
            refreshCanonicalConstraints(eventId, null);
            publishChange(eventId, version, page.correlationId(), page.causationId());
        }
        relationClaimLinks.refresh(affectedEvents, page.correlationId(), page.causationId());
        return changed;
    }

    private void assertCurrentReconciliationPage(EventMembershipReassignmentPage page) {
        var current = jdbcClient
                .sql("""
                SELECT EXISTS (
                    SELECT 1 FROM event_reconciliation_operations
                    WHERE operation_id=:id AND operation_version=:version
                      AND status='RUNNING' AND lock_token=:token)
                """)
                .param("id", page.operationId())
                .param("version", page.operationVersion())
                .param("token", page.leaseToken())
                .query(Boolean.class)
                .single();
        if (!current) throw new IllegalStateException("event reconciliation page is stale or fenced");
    }

    private void lockEvents(Iterable<UUID> eventIds) {
        eventIds.forEach(eventId -> {
            var found =
                    jdbcClient.sql("""
                    SELECT id FROM events WHERE id=:id FOR UPDATE
                    """).param("id", eventId).query(UUID.class).optional();
            if (found.isEmpty()) throw new IllegalStateException("Event not found: " + eventId);
        });
    }

    /**
     * Supersedes the active assignment of each mention, then refreshes every affected Event once:
     * membership version, canonical constraints, change publication and relation-claim links.
     * Mention locks are taken in id order before any Event row, like {@link #write}.
     */
    private int detach(List<UUID> mentionIds, UUID correlationId) {
        var affected = new TreeMap<UUID, Boolean>();
        var detached = 0;
        for (var mentionId : mentionIds.stream().distinct().sorted().toList()) {
            lockMention(mentionId);
            var active = findActiveAssignment(mentionId);
            if (active.isEmpty()) continue;
            supersedeAssignment(active.orElseThrow());
            recordAssignment(
                    mentionId,
                    EventAssignmentState.UNASSIGNED,
                    Optional.empty(),
                    "SOURCE_RUN_SUPERSEDED",
                    "source-run-supersession-v1",
                    correlationId,
                    correlationId);
            affected.put(active.orElseThrow().eventId(), Boolean.TRUE);
            detached++;
        }
        for (var eventId : affected.keySet()) {
            var version = incrementMembershipVersion(eventId);
            refreshCanonicalConstraints(eventId, null);
            publishChange(eventId, version, correlationId, correlationId);
        }
        relationClaimLinks.refresh(affected.keySet(), correlationId, correlationId);
        return detached;
    }

    private void recordAssignment(
            UUID mentionId,
            EventAssignmentState state,
            Optional<UUID> eventId,
            String reasonCode,
            String policyVersion,
            UUID correlationId,
            UUID causationId) {
        var recorded = assignmentLedger.record(new MentionAssignmentChange(
                mentionId, state, eventId, reasonCode, policyVersion, correlationId, causationId));
        if (recorded.changed()) {
            propositionBindings.refreshForMention(mentionId, correlationId, causationId);
        }
    }

    private boolean superseded(UUID mentionId) {
        return jdbcClient
                .sql("""
                        SELECT EXISTS (
                            SELECT 1
                            FROM event_mentions mention
                            JOIN event_extraction_run_supersessions supersession
                              ON supersession.superseded_run_id = mention.extraction_run_id
                            WHERE mention.id = :mentionId
                        )
                        """)
                .param("mentionId", mentionId)
                .query(Boolean.class)
                .single();
    }

    private void lockMention(UUID mentionId) {
        var lockKey = mentionId.getMostSignificantBits() ^ mentionId.getLeastSignificantBits();
        jdbcClient
                .sql("""
                        SELECT pg_advisory_xact_lock(
                            CAST(:lockKey AS BIGINT)
                        )
                        """)
                .param("lockKey", lockKey)
                .query((row, rowNumber) -> Boolean.TRUE)
                .single();
    }

    private Optional<PersistedDecision> findExisting(EventResolutionWriteCommand command) {
        return jdbcClient
                .sql("""
                        SELECT id,
                               outcome,
                               reason,
                               resolution_policy_version,
                               selected_candidate_event_id,
                               resolved_event_id,
                               assignment_id,
                               resulting_membership_version
                        FROM event_resolution_decisions
                        WHERE mention_id = :mentionId
                          AND processing_version = :processingVersion
                        """)
                .param("mentionId", command.mentionId())
                .param("processingVersion", command.processingVersion())
                .query((row, rowNumber) -> new PersistedDecision(
                        row.getObject("id", UUID.class),
                        EventResolutionOutcome.valueOf(row.getString("outcome")),
                        row.getString("reason"),
                        row.getString("resolution_policy_version"),
                        row.getObject("selected_candidate_event_id", UUID.class),
                        row.getObject("resolved_event_id", UUID.class),
                        row.getObject("assignment_id", UUID.class),
                        row.getObject("resulting_membership_version", Long.class)))
                .optional();
    }

    private Optional<ActiveAssignment> findActiveAssignment(UUID mentionId) {
        return jdbcClient
                .sql("""
                        SELECT id, event_id
                        FROM event_mention_assignments
                        WHERE mention_id = :mentionId
                          AND active
                        FOR UPDATE
                        """)
                .param("mentionId", mentionId)
                .query((row, rowNumber) ->
                        new ActiveAssignment(row.getObject("id", UUID.class), row.getObject("event_id", UUID.class)))
                .optional();
    }

    private EventResolutionWriteResult attach(
            EventResolutionWriteCommand command, Optional<ActiveAssignment> activeAssignment) {
        var eventId = command.decision().selectedEventId().orElseThrow();
        var expectedVersion = command.expectedMembershipVersion();
        var resultingVersion = jdbcClient
                .sql("""
                        UPDATE events
                        SET membership_version = membership_version + 1,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :eventId
                          AND membership_version = :expectedVersion
                          AND consistency_status = 'CONSISTENT'
                        RETURNING membership_version
                        """)
                .param("eventId", eventId)
                .param("expectedVersion", expectedVersion)
                .query(Long.class)
                .optional()
                .orElseThrow(() -> new StaleEventMembershipException(eventId, expectedVersion));
        activeAssignment.ifPresent(this::supersedeAssignment);
        var previousEventId =
                activeAssignment.map(ActiveAssignment::eventId).filter(previous -> !previous.equals(eventId));
        var previousVersion = previousEventId.map(this::incrementMembershipVersion);
        var assignmentId = insertAssignment(command, eventId);
        insertDecision(command, eventId, assignmentId, expectedVersion, resultingVersion);
        previousEventId.ifPresent(previous -> {
            refreshCanonicalConstraints(previous, null);
            publishChange(command, previous, previousVersion.orElseThrow());
        });
        refreshCanonicalConstraints(eventId, command.requestedDecisionId());
        publishChange(command, eventId, resultingVersion);
        return result(command, eventId, assignmentId, resultingVersion, false);
    }

    private EventResolutionWriteResult create(
            EventResolutionWriteCommand command, Optional<ActiveAssignment> activeAssignment) {
        var draft = command.newEvent().orElseThrow();
        insertEvent(draft, provisionalFoundingDecision(command.decision().reason()));
        activeAssignment.ifPresent(this::supersedeAssignment);
        var previousEventId = activeAssignment.map(ActiveAssignment::eventId);
        var previousVersion = previousEventId.map(this::incrementMembershipVersion);
        var assignmentId = insertAssignment(command, draft.eventId());
        insertDecision(command, draft.eventId(), assignmentId, null, 1L);
        previousEventId.ifPresent(previous -> {
            refreshCanonicalConstraints(previous, null);
            publishChange(command, previous, previousVersion.orElseThrow());
        });
        refreshCanonicalConstraints(draft.eventId(), command.requestedDecisionId());
        publishChange(command, draft.eventId(), 1L);
        return result(command, draft.eventId(), assignmentId, 1L, false);
    }

    private EventResolutionWriteResult defer(
            EventResolutionWriteCommand command, Optional<ActiveAssignment> activeAssignment) {
        activeAssignment.ifPresent(this::supersedeAssignment);
        var previousEventId = activeAssignment.map(ActiveAssignment::eventId);
        var previousVersion = previousEventId.map(this::incrementMembershipVersion);
        insertDecision(command, null, null, null, null);
        previousEventId.ifPresent(previous -> {
            refreshCanonicalConstraints(previous, null);
            publishChange(command, previous, previousVersion.orElseThrow());
        });
        return result(command, null, null, null, false);
    }

    private void supersedeAssignment(ActiveAssignment assignment) {
        var updated = jdbcClient
                .sql("""
                        UPDATE event_mention_assignments
                        SET active = FALSE,
                            superseded_at = CURRENT_TIMESTAMP
                        WHERE id = :assignmentId
                          AND active
                        """)
                .param("assignmentId", assignment.assignmentId())
                .update();
        if (updated != 1) {
            throw new IllegalStateException("Active assignment changed concurrently: " + assignment.assignmentId());
        }
    }

    private long incrementMembershipVersion(UUID eventId) {
        return jdbcClient
                .sql("""
                        UPDATE events
                        SET membership_version = membership_version + 1,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :eventId
                        RETURNING membership_version
                        """)
                .param("eventId", eventId)
                .query(Long.class)
                .optional()
                .orElseThrow(() -> new IllegalStateException("Event not found: " + eventId));
    }

    private void publishChange(EventResolutionWriteCommand command, UUID eventId, long membershipVersion) {
        publishChange(eventId, membershipVersion, command.correlationId(), command.causationId());
    }

    private void publishChange(UUID eventId, long membershipVersion, UUID correlationId, UUID causationId) {
        eventChangePublisher.publish(new CanonicalEventChanged(
                UUID.randomUUID(),
                eventId,
                membershipVersion,
                correlationId,
                causationId,
                clock.instant(),
                CanonicalEventChanged.CURRENT_SCHEMA_VERSION));
    }

    private void insertEvent(CanonicalEventDraft draft, boolean forceProvisional) {
        var seed = constraintAggregator.aggregate(
                draft.eventType(),
                List.of(new MentionResolutionFacts(
                        draft.eventType(), draft.time(), draft.identities(), draft.lifecycle())),
                1);
        jdbcClient
                .sql("""
                        INSERT INTO events (
                            id,
                            canonical_type,
                            raw_type_label,
                            classification_state,
                            classification_version,
                            canonical_constraints,
                            membership_version,
                            consistency_status,
                            identity_status,
                            lifecycle_status
                        )
                        VALUES (
                            :id,
                            :canonicalType,
                            :rawTypeLabel,
                            :classificationState,
                            :classificationVersion,
                            CAST(:canonicalConstraints AS JSONB),
                            1,
                            :consistencyStatus,
                            :identityStatus,
                            :lifecycleStatus
                        )
                        """)
                .param("id", draft.eventId())
                .param(
                        "canonicalType",
                        draft.eventType() == null ? null : draft.eventType().name(),
                        Types.VARCHAR)
                .param("rawTypeLabel", draft.rawTypeLabel())
                .param("classificationState", draft.classificationState())
                .param("classificationVersion", draft.classificationVersion())
                .param("canonicalConstraints", json(storedConstraints(seed, draft.lifecycle())))
                .param("consistencyStatus", seed.consistencyStatus().name())
                .param("identityStatus", identityStatus(draft.eventType(), seed.identities(), forceProvisional))
                .param("lifecycleStatus", draft.lifecycle().name())
                .update();
    }

    private void refreshCanonicalConstraints(UUID eventId, UUID resolutionDecisionId) {
        var event = jdbcClient
                .sql("""
                        SELECT canonical_type,
                               raw_type_label,
                               classification_state,
                               classification_version,
                               membership_version,
                               lifecycle_status
                        FROM events
                        WHERE id = :eventId
                        """)
                .param("eventId", eventId)
                .query((row, rowNumber) -> new CanonicalEventState(
                        eventType(row.getString("canonical_type")),
                        row.getLong("membership_version"),
                        EventLifecycleStatus.valueOf(row.getString("lifecycle_status")),
                        row.getString("raw_type_label"),
                        row.getString("classification_state"),
                        row.getLong("classification_version")))
                .single();
        var assigned = jdbcClient
                .sql("""
                        SELECT assignment.mention_id,
                               mention.modality,
                               decision.source_facts::text AS source_facts,
                               decision.reason AS resolution_reason
                        FROM event_mention_assignments assignment
                        JOIN event_mentions mention
                          ON mention.id = assignment.mention_id
                        LEFT JOIN LATERAL (
                            SELECT source_facts, reason
                            FROM event_resolution_decisions
                            WHERE assignment_id = assignment.id OR mention_id = assignment.mention_id
                            ORDER BY (assignment_id = assignment.id) DESC, created_at DESC, id DESC
                            LIMIT 1
                        ) decision ON TRUE
                        WHERE assignment.event_id = :eventId
                          AND assignment.active
                        ORDER BY assignment.mention_id
                        """)
                .param("eventId", eventId)
                .query((row, rowNumber) -> new AssignedMentionFacts(
                        row.getObject("mention_id", UUID.class),
                        EventModality.valueOf(row.getString("modality")),
                        row.getString("source_facts"),
                        row.getString("resolution_reason")))
                .list();
        var facts = assigned.stream()
                .filter(row -> row.sourceFacts() != null)
                .map(row -> readSourceFacts(row.sourceFacts(), row.modality()))
                .toList();
        var aggregation = constraintAggregator.aggregate(event.eventType(), facts, assigned.size());
        var lifecycle = EventLifecycleStatus.aggregate(
                Optional.of(event.lifecycle()),
                assigned.stream().map(AssignedMentionFacts::modality).toList());
        var constraintsJson = json(storedConstraints(aggregation, lifecycle));
        jdbcClient
                .sql("""
                        UPDATE events
                        SET canonical_constraints = CAST(:constraints AS JSONB),
                            consistency_status = :consistencyStatus,
                            identity_status = :identityStatus,
                            lifecycle_status = :lifecycleStatus,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :eventId
                        """)
                .param("constraints", constraintsJson)
                .param("consistencyStatus", aggregation.consistencyStatus().name())
                .param(
                        "identityStatus",
                        identityStatus(
                                event.eventType(),
                                aggregation.identities(),
                                assigned.stream().anyMatch(row -> provisionalFoundingDecision(row.resolutionReason()))))
                .param("lifecycleStatus", lifecycle.name())
                .param("eventId", eventId)
                .update();
        insertConstraintSnapshot(eventId, event, constraintsJson, aggregation, lifecycle, resolutionDecisionId);
    }

    private void insertConstraintSnapshot(
            UUID eventId,
            CanonicalEventState event,
            String constraintsJson,
            CanonicalConstraintAggregation aggregation,
            EventLifecycleStatus lifecycle,
            UUID resolutionDecisionId) {
        var snapshotVersion =
                jdbcClient.sql("""
                        SELECT COALESCE(MAX(snapshot_version), 0) + 1
                        FROM event_constraint_snapshots
                        WHERE event_id = :eventId
                        """).param("eventId", eventId).query(Long.class).single();
        jdbcClient
                .sql("""
                        INSERT INTO event_constraint_snapshots (
                            event_id,
                            snapshot_version,
                            membership_version,
                            canonical_type,
                            raw_type_label,
                            classification_state,
                            classification_version,
                            canonical_constraints,
                            consistency_status,
                            lifecycle_status,
                            resolution_decision_id
                        )
                        VALUES (
                            :eventId,
                            :snapshotVersion,
                            :membershipVersion,
                            :canonicalType,
                            :rawTypeLabel,
                            :classificationState,
                            :classificationVersion,
                            CAST(:canonicalConstraints AS JSONB),
                            :consistencyStatus,
                            :lifecycleStatus,
                            :resolutionDecisionId
                        )
                        """)
                .param("eventId", eventId)
                .param("snapshotVersion", snapshotVersion)
                .param("membershipVersion", event.membershipVersion())
                .param(
                        "canonicalType",
                        event.eventType() == null ? null : event.eventType().name(),
                        Types.VARCHAR)
                .param("rawTypeLabel", event.rawTypeLabel())
                .param("classificationState", event.classificationState())
                .param("classificationVersion", event.classificationVersion())
                .param("canonicalConstraints", constraintsJson)
                .param("consistencyStatus", aggregation.consistencyStatus().name())
                .param("lifecycleStatus", lifecycle.name())
                .param("resolutionDecisionId", resolutionDecisionId)
                .update();
    }

    private MentionResolutionFacts readSourceFacts(String json, EventModality modality) {
        try {
            var tree = (ObjectNode) objectMapper.readTree(json);
            // Decisions stored before lifecycle existed derive it from the
            // immutable mention modality.
            if (!tree.hasNonNull("lifecycle")) {
                tree.put("lifecycle", EventLifecycleStatus.from(modality).name());
            }
            if (!tree.hasNonNull("rawTypeLabel")) {
                tree.put("rawTypeLabel", tree.path("eventType").asText("UNCLASSIFIED"));
            }
            if (!tree.hasNonNull("classificationState")) {
                tree.put("classificationState", tree.hasNonNull("eventType") ? "MAPPED" : "UNCLASSIFIED");
            }
            if (!tree.hasNonNull("classificationVersion")) tree.put("classificationVersion", 1);
            return objectMapper.treeToValue(tree, MentionResolutionFacts.class);
        } catch (RuntimeException exception) {
            throw new IllegalStateException("Stored resolution decision contains invalid source facts", exception);
        }
    }

    private static StoredCanonicalConstraints storedConstraints(
            CanonicalConstraintAggregation aggregation, EventLifecycleStatus lifecycle) {
        return new StoredCanonicalConstraints(
                CanonicalConstraintAggregator.CONSTRAINTS_SCHEMA_VERSION,
                aggregation.aggregationVersion(),
                aggregation.sourceMentionCount(),
                aggregation.time(),
                aggregation.identities(),
                lifecycle,
                aggregation.conflicts().stream().sorted().toList());
    }

    private UUID insertAssignment(EventResolutionWriteCommand command, UUID eventId) {
        return insertAssignment(command.mentionId(), eventId, command.decision().policyVersion());
    }

    private UUID insertAssignment(UUID mentionId, UUID eventId, String policyVersion) {
        var assignmentId = UUID.randomUUID();
        var assignmentVersion = nextAssignmentVersion(mentionId);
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
                            :resolutionPolicyVersion,
                            TRUE
                        )
                """)
                .param("id", assignmentId)
                .param("mentionId", mentionId)
                .param("eventId", eventId)
                .param("assignmentVersion", assignmentVersion)
                .param("resolutionPolicyVersion", policyVersion)
                .update();
        return assignmentId;
    }

    private long nextAssignmentVersion(UUID mentionId) {
        return jdbcClient
                .sql("""
                        SELECT COALESCE(MAX(assignment_version), -1) + 1
                        FROM event_mention_assignments
                        WHERE mention_id = :mentionId
                        """)
                .param("mentionId", mentionId)
                .query(Long.class)
                .single();
    }

    private void insertDecision(
            EventResolutionWriteCommand command,
            UUID resolvedEventId,
            UUID assignmentId,
            Long expectedMembershipVersion,
            Long resultingMembershipVersion) {
        var selectedEventId = command.decision().selectedEventId().orElse(null);
        var candidateJson = command.candidateSnapshot().map(this::json).orElse(null);
        jdbcClient
                .sql("""
                        INSERT INTO event_resolution_decisions (
                            id,
                            mention_id,
                            processing_version,
                            outcome,
                            reason,
                            resolution_policy_version,
                            selected_candidate_event_id,
                            resolved_event_id,
                            assignment_id,
                            expected_membership_version,
                            resulting_membership_version,
                            source_facts,
                            candidate_snapshot,
                            verification_results,
                            active_concurrent_backlog
                        )
                        VALUES (
                            :id,
                            :mentionId,
                            :processingVersion,
                            :outcome,
                            :reason,
                            :resolutionPolicyVersion,
                            :selectedEventId,
                            :resolvedEventId,
                            :assignmentId,
                            :expectedMembershipVersion,
                            :resultingMembershipVersion,
                            CAST(:sourceFacts AS JSONB),
                            CAST(:candidateSnapshot AS JSONB),
                            CAST(:verificationResults AS JSONB),
                            :activeConcurrentBacklog
                        )
                        """)
                .param("id", command.requestedDecisionId())
                .param("mentionId", command.mentionId())
                .param("processingVersion", command.processingVersion())
                .param("outcome", command.decision().outcome().name())
                .param("reason", command.decision().reason().name())
                .param("resolutionPolicyVersion", command.decision().policyVersion())
                .param("selectedEventId", selectedEventId, Types.OTHER)
                .param("resolvedEventId", resolvedEventId, Types.OTHER)
                .param("assignmentId", assignmentId, Types.OTHER)
                .param("expectedMembershipVersion", expectedMembershipVersion, Types.BIGINT)
                .param("resultingMembershipVersion", resultingMembershipVersion, Types.BIGINT)
                .param("sourceFacts", json(command.sourceFacts()))
                .param("candidateSnapshot", candidateJson, Types.VARCHAR)
                .param("verificationResults", json(command.evaluations()))
                .param("activeConcurrentBacklog", command.activeConcurrentBacklog())
                .update();
    }

    private EventResolutionWriteResult result(
            EventResolutionWriteCommand command,
            UUID eventId,
            UUID assignmentId,
            Long resultingMembershipVersion,
            boolean replayed) {
        return new EventResolutionWriteResult(
                command.requestedDecisionId(),
                command.decision().outcome(),
                Optional.ofNullable(eventId),
                Optional.ofNullable(assignmentId),
                Optional.ofNullable(resultingMembershipVersion),
                replayed);
    }

    private String json(Object value) {
        return objectMapper.valueToTree(value).toString();
    }

    private static String identityStatus(
            EventType eventType, ConfirmedIdentityFacts identities, boolean forceProvisional) {
        return forceProvisional
                        || identities.hasProvisionalIdentities()
                        || eventType == null && !hasConfirmedIdentity(identities)
                        || eventType != null && !EVENT_TYPE_POLICY.hasRequiredIdentities(eventType, identities)
                ? "PROVISIONAL"
                : "CONFIRMED";
    }

    private static boolean hasConfirmedIdentity(ConfirmedIdentityFacts identities) {
        var provisional = identities.provisionalEntityIds();
        if (identities.locationIds().stream().anyMatch(id -> !provisional.contains(id))) return true;
        return identities.participantIdsByRole().values().stream()
                .flatMap(Set::stream)
                .anyMatch(id -> !provisional.contains(id));
    }

    private static boolean provisionalFoundingDecision(ResolutionDecisionReason reason) {
        return reason == ResolutionDecisionReason.FIRST_SEEN_INCOMPLETE
                || reason == ResolutionDecisionReason.NO_ADMISSIBLE_CANDIDATE_PROVISIONAL;
    }

    private static boolean provisionalFoundingDecision(String reason) {
        return ResolutionDecisionReason.FIRST_SEEN_INCOMPLETE.name().equals(reason)
                || ResolutionDecisionReason.NO_ADMISSIBLE_CANDIDATE_PROVISIONAL
                        .name()
                        .equals(reason);
    }

    private record StoredCanonicalConstraints(
            String schemaVersion,
            String aggregationVersion,
            int sourceMentionCount,
            NormalizedEventTime time,
            ConfirmedIdentityFacts identities,
            EventLifecycleStatus lifecycleStatus,
            List<CanonicalConstraintConflict> conflicts) {}

    private record AssignedMentionFacts(
            UUID mentionId, EventModality modality, String sourceFacts, String resolutionReason) {}

    private record CanonicalEventState(
            EventType eventType,
            long membershipVersion,
            EventLifecycleStatus lifecycle,
            String rawTypeLabel,
            String classificationState,
            long classificationVersion) {}

    private static EventType eventType(String value) {
        return value == null ? null : EventType.valueOf(value);
    }

    private record ActiveAssignment(UUID assignmentId, UUID eventId) {}

    private record PersistedDecision(
            UUID decisionId,
            EventResolutionOutcome outcome,
            String reason,
            String policyVersion,
            UUID selectedEventId,
            UUID resolvedEventId,
            UUID assignmentId,
            Long resultingMembershipVersion) {

        private EventResolutionWriteResult asReplay(EventResolutionWriteCommand command) {
            var requested = command.decision();
            var sameSelectedEvent =
                    Objects.equals(selectedEventId, requested.selectedEventId().orElse(null));
            if (outcome != requested.outcome()
                    || !reason.equals(requested.reason().name())
                    || !policyVersion.equals(requested.policyVersion())
                    || !sameSelectedEvent) {
                throw new ResolutionReplayConflictException(command.mentionId(), command.processingVersion());
            }
            return new EventResolutionWriteResult(
                    decisionId,
                    outcome,
                    Optional.ofNullable(resolvedEventId),
                    Optional.ofNullable(assignmentId),
                    Optional.ofNullable(resultingMembershipVersion),
                    true);
        }
    }
}
