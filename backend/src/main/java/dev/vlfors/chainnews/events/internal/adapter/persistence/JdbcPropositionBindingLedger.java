package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.causalendpoints.CausalEndpointReference;
import dev.vlfors.chainnews.events.causalendpoints.OpenCausalPropositionChanged;
import dev.vlfors.chainnews.events.internal.application.port.PropositionBindingLedger;
import dev.vlfors.chainnews.events.internal.application.proposition.PropositionBinding;
import dev.vlfors.chainnews.events.relationclaims.EventRelationPropositionBindingChanged;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.Types;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;

@Repository
class JdbcPropositionBindingLedger implements PropositionBindingLedger {
    private static final String AGGREGATE_TYPE = "EVENT_RELATION_PROPOSITION_BINDING";
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final JdbcOpenPropositionLifecycle openLifecycle;

    JdbcPropositionBindingLedger(JdbcClient jdbc, ObjectMapper objectMapper, Clock clock) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.openLifecycle = new JdbcOpenPropositionLifecycle(jdbc);
    }

    @Override
    @Transactional
    public int refreshForMention(UUID mentionId, UUID correlationId, UUID causationId) {
        var propositions =
                jdbc.sql("""
                        SELECT DISTINCT proposition_id
                        FROM event_relation_proposition_endpoints
                        WHERE current AND mention_id = :mentionId
                        ORDER BY proposition_id
                        """).param("mentionId", mentionId).query(UUID.class).list();
        var changed = 0;
        for (var propositionId : propositions) {
            if (refresh(propositionId, correlationId, causationId)) changed++;
        }
        return changed;
    }

    private boolean refresh(UUID propositionId, UUID correlationId, UUID causationId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('proposition-binding-v3:' || :id, 0))")
                .param("id", propositionId.toString())
                .query((row, number) -> Boolean.TRUE)
                .single();
        var rows = jdbc.sql("""
                        SELECT endpoint.side, endpoint.material_fingerprint AS endpoint_fingerprint,
                               assignment.event_id, assignment.assignment_version,
                               EXISTS (
                                   SELECT 1 FROM event_relation_claims claim
                                   JOIN event_extraction_run_supersessions supersession
                                     ON supersession.superseded_run_id = claim.extraction_run_id
                                   WHERE claim.id = endpoint.proposition_id
                               ) AS superseded
                        FROM event_relation_proposition_endpoints endpoint
                        LEFT JOIN event_mention_assignment_versions assignment
                          ON assignment.mention_id = endpoint.mention_id AND assignment.current
                         AND assignment.state = 'ASSIGNED'
                        WHERE endpoint.proposition_id = :propositionId AND endpoint.current
                        ORDER BY endpoint.side
                        """)
                .param("propositionId", propositionId)
                .query((row, number) -> new Endpoint(
                        row.getString("side"),
                        Optional.ofNullable(row.getObject("event_id", UUID.class)),
                        Optional.ofNullable(row.getObject("assignment_version", Long.class)),
                        row.getString("endpoint_fingerprint").strip(),
                        row.getBoolean("superseded")))
                .list();
        var cause = side(rows, "CAUSE");
        var effect = side(rows, "EFFECT");
        var decision = PropositionBinding.decide(
                propositionId,
                new PropositionBinding.Side(cause.eventId(), cause.assignmentVersion(), cause.fingerprint()),
                new PropositionBinding.Side(effect.eventId(), effect.assignmentVersion(), effect.fingerprint()),
                cause.superseded() || effect.superseded());
        var current = jdbc.sql("""
                        SELECT binding_version, state, material_fingerprint, cause_event_id, effect_event_id
                        FROM event_relation_proposition_binding_versions
                        WHERE proposition_id = :id AND current
                        FOR UPDATE
                        """)
                .param("id", propositionId)
                .query((row, number) -> new Current(
                        row.getLong("binding_version"),
                        row.getString("state"),
                        row.getString("material_fingerprint").strip(),
                        Optional.ofNullable(row.getObject("cause_event_id", UUID.class)),
                        Optional.ofNullable(row.getObject("effect_event_id", UUID.class))))
                .optional();
        var affectedEvents = new TreeSet<UUID>();
        current.ifPresent(value -> {
            value.causeEventId().ifPresent(affectedEvents::add);
            value.effectEventId().ifPresent(affectedEvents::add);
        });
        decision.causeEventId().ifPresent(affectedEvents::add);
        decision.effectEventId().ifPresent(affectedEvents::add);
        lockDossierEvents(affectedEvents);
        if (current.isPresent() && current.orElseThrow().fingerprint().equals(decision.fingerprint())) return false;
        current.ifPresent(value -> jdbc.sql("""
                        UPDATE event_relation_proposition_binding_versions SET current = FALSE
                        WHERE proposition_id = :id AND binding_version = :version AND current
                        """)
                .param("id", propositionId)
                .param("version", value.version())
                .update());
        var version = current.map(value -> value.version() + 1).orElse(1L);
        jdbc.sql("""
                        INSERT INTO event_relation_proposition_binding_versions (
                            proposition_id, binding_version, state, cause_event_id, effect_event_id,
                            cause_assignment_version, effect_assignment_version, reason_code,
                            material_fingerprint, supersedes_version, current
                        ) VALUES (
                            :propositionId, :version, :state, :causeEvent, :effectEvent,
                            :causeVersion, :effectVersion, :reason, :fingerprint, :supersedes, TRUE
                        )
                        """)
                .param("propositionId", propositionId)
                .param("version", version)
                .param("state", decision.state().name())
                .param("causeEvent", decision.causeEventId().orElse(null), Types.OTHER)
                .param("effectEvent", decision.effectEventId().orElse(null), Types.OTHER)
                .param("causeVersion", decision.causeAssignmentVersion().orElse(null), Types.BIGINT)
                .param("effectVersion", decision.effectAssignmentVersion().orElse(null), Types.BIGINT)
                .param("reason", decision.reasonCode())
                .param("fingerprint", decision.fingerprint())
                .param("supersedes", current.map(Current::version).orElse(null), Types.BIGINT)
                .update();
        publish(propositionId, version, decision, correlationId, causationId);
        publishOpenBothPending(propositionId, version, decision, current, correlationId, causationId);
        return true;
    }

    private void lockDossierEvents(Iterable<UUID> eventIds) {
        eventIds.forEach(eventId -> jdbc.sql("""
                        SELECT pg_advisory_xact_lock(
                            hashtextextended('reviewer-dossier-event-v1:' || :id, 0))
                        """)
                .param("id", eventId.toString())
                .query((row, number) -> Boolean.TRUE)
                .single());
    }

    private void publish(
            UUID propositionId,
            long version,
            PropositionBinding.Decision decision,
            UUID correlationId,
            UUID causationId) {
        var message = new EventRelationPropositionBindingChanged(
                UUID.randomUUID(),
                EventRelationPropositionBindingChanged.CURRENT_SCHEMA_VERSION,
                propositionId,
                version,
                decision.state().name(),
                decision.causeEventId(),
                decision.effectEventId(),
                decision.reasonCode(),
                decision.fingerprint(),
                correlationId,
                causationId,
                clock.instant());
        jdbc.sql("""
                        INSERT INTO outbox_events (
                            event_id, aggregate_type, aggregate_id, aggregate_version, event_type, topic,
                            partition_key, correlation_id, causation_id, schema_version, payload,
                            status, attempt_count, available_at, created_at
                        ) VALUES (
                            :messageId, :aggregateType, :propositionId, :version, :eventType, :topic,
                            :partitionKey, :correlationId, :causationId, :schemaVersion, CAST(:payload AS JSONB),
                            'PENDING', 0, :createdAt, :createdAt
                        )
                        """)
                .param("messageId", message.messageId())
                .param("aggregateType", AGGREGATE_TYPE)
                .param("propositionId", propositionId)
                .param("version", version)
                .param("eventType", EventRelationPropositionBindingChanged.EVENT_TYPE)
                .param("topic", EventRelationPropositionBindingChanged.TOPIC)
                .param("partitionKey", propositionId.toString())
                .param("correlationId", correlationId)
                .param("causationId", causationId)
                .param("schemaVersion", message.schemaVersion())
                .param("payload", objectMapper.writeValueAsString(message))
                .param("createdAt", message.occurredAt().atOffset(ZoneOffset.UTC))
                .update();
    }

    /**
     * The general binding ledger is the only projection that can see a proposition while both
     * endpoints are still mentions. Publish that state into the same open-endpoint path used by
     * one-side pending propositions, then retire it as soon as either endpoint is assigned.
     */
    private void publishOpenBothPending(
            UUID propositionId,
            long version,
            PropositionBinding.Decision decision,
            Optional<Current> previous,
            UUID correlationId,
            UUID causationId) {
        var eligible = openEligible(propositionId);
        var wasOpen = eligible
                && previous.map(Current::state)
                        .filter(PropositionBinding.State.PENDING.name()::equals)
                        .isPresent();
        var isOpen = eligible && decision.state() == PropositionBinding.State.PENDING;
        if (!wasOpen && !isOpen) return;

        var endpoints = jdbc.sql("""
                        SELECT claim.cause_mention_id, claim.effect_mention_id,
                               cause.endpoint_version AS cause_version,
                               cause.material_fingerprint AS cause_fingerprint,
                               effect.endpoint_version AS effect_version,
                               effect.material_fingerprint AS effect_fingerprint
                        FROM event_relation_claims claim
                        JOIN event_relation_proposition_endpoints cause
                          ON cause.proposition_id=claim.id AND cause.side='CAUSE' AND cause.current
                        JOIN event_relation_proposition_endpoints effect
                          ON effect.proposition_id=claim.id AND effect.side='EFFECT' AND effect.current
                        WHERE claim.id=:id
                        """)
                .param("id", propositionId)
                .query((row, number) -> new OpenEndpoints(
                        row.getObject("cause_mention_id", UUID.class),
                        row.getObject("effect_mention_id", UUID.class),
                        row.getLong("cause_version"),
                        row.getString("cause_fingerprint").strip(),
                        row.getLong("effect_version"),
                        row.getString("effect_fingerprint").strip()))
                .single();
        var lifecycle = openLifecycle.next(propositionId);
        var bindingId = lifecycle.bindingId();
        var source = reference(
                endpoints.causeMentionId(),
                endpoints.causeVersion(),
                endpoints.causeFingerprint(),
                isOpen ? null : decision.causeEventId().orElse(null));
        var target = reference(
                endpoints.effectMentionId(),
                endpoints.effectVersion(),
                endpoints.effectFingerprint(),
                isOpen ? null : decision.effectEventId().orElse(null));
        var status = isOpen ? "PENDING_BOTH_BINDING" : "RETIRED";
        var changed = new OpenCausalPropositionChanged(
                UUID.randomUUID(),
                bindingId,
                propositionId,
                status,
                source,
                target,
                List.of(),
                decision.fingerprint(),
                lifecycle.value(),
                correlationId,
                causationId,
                clock.instant(),
                OpenCausalPropositionChanged.CURRENT_SCHEMA_VERSION);
        jdbc.sql("""
                        INSERT INTO outbox_events (
                            event_id, aggregate_type, aggregate_id, aggregate_version, event_type, topic,
                            partition_key, correlation_id, causation_id, schema_version, payload,
                            status, attempt_count, available_at, created_at
                        ) VALUES (
                            :messageId, :aggregateType, :bindingId, :version, :eventType, :topic,
                            :partitionKey, :correlationId, :causationId, :schemaVersion, CAST(:payload AS JSONB),
                            'PENDING', 0, :createdAt, :createdAt
                        )
                        """)
                .param("messageId", changed.messageId())
                .param("aggregateType", AGGREGATE_TYPE)
                .param("bindingId", bindingId)
                .param("version", lifecycle.value())
                .param("eventType", OpenCausalPropositionChanged.EVENT_TYPE)
                .param("topic", OpenCausalPropositionChanged.TOPIC)
                .param("partitionKey", bindingId.toString())
                .param("correlationId", correlationId)
                .param("causationId", causationId)
                .param("schemaVersion", changed.schemaVersion())
                .param("payload", objectMapper.writeValueAsString(changed))
                .param("createdAt", changed.occurredAt().atOffset(ZoneOffset.UTC))
                .update();
    }

    private boolean openEligible(UUID propositionId) {
        return jdbc.sql("""
                        SELECT EXISTS (
                            SELECT 1 FROM event_relation_claims claim
                            WHERE claim.id=:id AND claim.contract_version=2
                              AND claim.author_presents_as_explanation
                              AND claim.polarity='SUPPORTS' AND NOT claim.negated
                        )
                        """).param("id", propositionId).query(Boolean.class).single();
    }

    private static CausalEndpointReference reference(UUID mentionId, long revision, String fingerprint, UUID eventId) {
        return new CausalEndpointReference(
                mentionId,
                eventId == null ? CausalEndpointReference.Kind.MENTION : CausalEndpointReference.Kind.EVENT,
                List.of(mentionId),
                eventId,
                revision,
                fingerprint);
    }

    private static Endpoint side(List<Endpoint> rows, String name) {
        return rows.stream()
                .filter(row -> name.equals(row.side()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("missing " + name + " endpoint"));
    }

    private record Endpoint(
            String side,
            Optional<UUID> eventId,
            Optional<Long> assignmentVersion,
            String fingerprint,
            boolean superseded) {}

    private record Current(
            long version,
            String state,
            String fingerprint,
            Optional<UUID> causeEventId,
            Optional<UUID> effectEventId) {}

    private record OpenEndpoints(
            UUID causeMentionId,
            UUID effectMentionId,
            long causeVersion,
            String causeFingerprint,
            long effectVersion,
            String effectFingerprint) {}
}
