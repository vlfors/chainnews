package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.causalendpoints.CausalEndpointReference;
import dev.vlfors.chainnews.events.causalendpoints.OpenCausalPropositionChanged;
import dev.vlfors.chainnews.events.internal.application.proposition.PendingPropositionBinding;
import dev.vlfors.chainnews.events.relationclaims.EventRelationPropositionPendingChanged;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * REL-78: projects a proposition whose cause or effect mention has no active assignment.
 * Candidates read the published fact, not this table.
 */
@Repository
class JdbcPendingPropositionBindings {
    static final String AGGREGATE_TYPE = "EVENT_RELATION_PROPOSITION_PENDING";

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final JdbcOpenPropositionLifecycle openLifecycle;

    JdbcPendingPropositionBindings(JdbcClient jdbc, ObjectMapper objectMapper, Clock clock) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.openLifecycle = new JdbcOpenPropositionLifecycle(jdbc);
    }

    void refresh(Collection<UUID> eventIds, UUID correlationId, UUID causationId) {
        if (eventIds.isEmpty()) return;
        var ids = List.copyOf(eventIds);
        var desired = desired(ids);
        var existing = existing(ids);
        for (var stored : existing.values()) {
            if (!desired.containsKey(stored.propositionId())) {
                var promoted = promoted(stored.propositionId());
                if (promoted.isPresent()) {
                    var value = promoted.orElseThrow();
                    if (!"PROMOTED".equals(stored.status())
                            || !stored.fingerprint().equals(value.fingerprint())) {
                        promote(stored, value, correlationId, causationId);
                    }
                } else if (!"RETIRED".equals(stored.status())) {
                    retire(stored, correlationId, causationId);
                }
            }
        }
        for (var decision : desired.values()) {
            var current = existing.get(decision.propositionId());
            if (current == null) insert(decision, correlationId, causationId);
            else if (!current.fingerprint().equals(decision.fingerprint())
                    || !current.status().equals(decision.status())) {
                write(current, decision, correlationId, causationId);
            }
        }
    }

    private Optional<Promoted> promoted(UUID propositionId) {
        return jdbc.sql("""
                SELECT binding.cause_event_id,binding.effect_event_id,binding.material_fingerprint
                FROM event_relation_proposition_binding_versions binding
                JOIN event_relation_claims claim ON claim.id=binding.proposition_id
                WHERE binding.proposition_id=:id AND binding.current AND binding.state='BOUND'
                  AND claim.contract_version=2 AND claim.author_presents_as_explanation
                  AND claim.polarity='SUPPORTS' AND NOT claim.negated
                  AND NOT EXISTS (
                      SELECT 1 FROM event_extraction_run_supersessions supersession
                      WHERE supersession.superseded_run_id=claim.extraction_run_id)
                """)
                .param("id", propositionId)
                .query((row, number) -> new Promoted(
                        row.getObject("cause_event_id", UUID.class),
                        row.getObject("effect_event_id", UUID.class),
                        row.getString("material_fingerprint").strip()))
                .optional();
    }

    private LinkedHashMap<UUID, PendingPropositionBinding.Decision> desired(List<UUID> ids) {
        var rows = jdbc.sql("""
                SELECT claim.id, claim.cause_mention_id, claim.effect_mention_id,
                       cause.event_id AS cause_event_id, effect.event_id AS effect_event_id
                FROM event_relation_claims claim
                LEFT JOIN event_mention_assignments cause
                  ON cause.mention_id = claim.cause_mention_id AND cause.active
                LEFT JOIN event_mention_assignments effect
                  ON effect.mention_id = claim.effect_mention_id AND effect.active
                WHERE claim.contract_version = 2
                  AND claim.author_presents_as_explanation
                  AND claim.polarity = 'SUPPORTS'
                  AND NOT claim.negated
                  AND ((cause.event_id IS NOT NULL AND effect.event_id IS NULL)
                    OR (cause.event_id IS NULL AND effect.event_id IS NOT NULL))
                  AND (cause.event_id IN (:ids) OR effect.event_id IN (:ids))
                  AND NOT EXISTS (
                      SELECT 1 FROM event_extraction_run_supersessions supersession
                      WHERE supersession.superseded_run_id = claim.extraction_run_id
                  )
                ORDER BY claim.id
                """)
                .param("ids", ids)
                .query((row, number) -> new OpenClaim(
                        row.getObject("id", UUID.class),
                        row.getObject("cause_mention_id", UUID.class),
                        row.getObject("effect_mention_id", UUID.class),
                        row.getObject("cause_event_id", UUID.class),
                        row.getObject("effect_event_id", UUID.class)))
                .list();
        var result = new LinkedHashMap<UUID, PendingPropositionBinding.Decision>();
        for (var row : rows) {
            var unresolved = row.causeEventId() == null ? row.causeMentionId() : row.effectMentionId();
            PendingPropositionBinding.decide(
                            row.propositionId(),
                            new PendingPropositionBinding.Side(row.causeMentionId(), row.causeEventId()),
                            new PendingPropositionBinding.Side(row.effectMentionId(), row.effectEventId()),
                            admissible(unresolved))
                    .ifPresent(decision -> result.put(decision.propositionId(), decision));
        }
        return result;
    }

    private List<UUID> admissible(UUID mentionId) {
        var row = jdbc.sql("""
                SELECT verification_results::text AS verification, candidate_snapshot::text AS snapshot
                FROM event_resolution_decisions
                WHERE mention_id = :mentionId AND outcome = 'DEFER_AMBIGUOUS'
                ORDER BY created_at DESC
                LIMIT 1
                """)
                .param("mentionId", mentionId)
                .query((rs, number) -> new String[] {rs.getString("verification"), rs.getString("snapshot")})
                .optional();
        if (row.isEmpty()) return List.of();
        var verified = eventIds(row.orElseThrow()[0], true);
        if (verified != null) return verified;
        var fromSnapshot = eventIds(row.orElseThrow()[1], false);
        return fromSnapshot == null ? List.of() : fromSnapshot;
    }

    /**
     * Verification entries exclude {@code REJECTED} and {@code INCONSISTENT}. An empty verification
     * falls back to the snapshot. A non-empty verification that rejects every event does not.
     * {@code TIME_UNKNOWN} stays admissible.
     */
    private List<UUID> eventIds(String json, boolean verification) {
        if (json == null || json.isBlank() || "null".equals(json)) return null;
        var node = objectMapper.readTree(json);
        var events = verification ? node : node.path("candidateEvents");
        if (!events.isArray() || events.isEmpty()) return null;
        var ids = new LinkedHashSet<UUID>();
        for (JsonNode event : events) {
            if (verification) {
                var status = event.path("status").asString("");
                if ("REJECTED".equals(status) || "INCONSISTENT".equals(status)) continue;
            }
            var text = event.path("eventId").asString(null);
            if (text != null && !text.isBlank()) ids.add(UUID.fromString(text));
        }
        if (verification && ids.isEmpty()) return List.of();
        return ids.stream().limit(PendingPropositionBinding.MAX_ALTERNATIVES).toList();
    }

    private LinkedHashMap<UUID, Stored> existing(List<UUID> ids) {
        var result = new LinkedHashMap<UUID, Stored>();
        jdbc.sql("""
                SELECT id, proposition_id, status, binding_fingerprint, version
                FROM event_relation_proposition_pending
                WHERE resolved_event_id IN (:ids)
                   OR unresolved_mention_id IN (
                        SELECT mention_id FROM event_mention_assignments
                        WHERE active AND event_id IN (:ids)
                   )
                   OR proposition_id IN (
                        SELECT claim.id
                        FROM event_relation_claims claim
                        JOIN event_mention_assignments assignment
                          ON assignment.active AND assignment.event_id IN (:ids)
                         AND assignment.mention_id IN (claim.cause_mention_id, claim.effect_mention_id)
                        WHERE claim.contract_version = 2
                   )
                """)
                .param("ids", ids)
                .query((row, number) -> new Stored(
                        row.getObject("id", UUID.class),
                        row.getObject("proposition_id", UUID.class),
                        row.getString("status"),
                        row.getString("binding_fingerprint").strip(),
                        row.getLong("version")))
                .list()
                .forEach(row -> result.put(row.propositionId(), row));
        return result;
    }

    private void insert(PendingPropositionBinding.Decision decision, UUID correlationId, UUID causationId) {
        var id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO event_relation_proposition_pending (
                    id, proposition_id, status, resolved_event_id, unresolved_mention_id, unresolved_side,
                    admissible_event_ids, binding_fingerprint, version
                ) VALUES (
                    :id, :propositionId, :status, :resolved, :mention, :side, CAST(:admissible AS UUID[]),
                    :fingerprint, 1
                )
                """)
                .param("id", id)
                .param("propositionId", decision.propositionId())
                .param("status", decision.status())
                .param("resolved", decision.resolvedEventId())
                .param("mention", decision.unresolvedMentionId())
                .param("side", decision.unresolvedSide())
                .param("admissible", literal(decision.admissibleEventIds()))
                .param("fingerprint", decision.fingerprint())
                .update();
        publish(
                id,
                decision.propositionId(),
                decision.status(),
                decision.resolvedEventId(),
                decision.unresolvedMentionId(),
                decision.unresolvedSide(),
                decision.admissibleEventIds(),
                decision.fingerprint(),
                1,
                correlationId,
                causationId);
    }

    private void write(
            Stored current, PendingPropositionBinding.Decision decision, UUID correlationId, UUID causationId) {
        var version = current.version() + 1;
        jdbc.sql("""
                UPDATE event_relation_proposition_pending
                SET status = :status, resolved_event_id = :resolved, unresolved_mention_id = :mention,
                    unresolved_side = :side, admissible_event_ids = CAST(:admissible AS UUID[]),
                    binding_fingerprint = :fingerprint, version = :version, updated_at = CURRENT_TIMESTAMP
                WHERE id = :id
                """)
                .param("id", current.id())
                .param("status", decision.status())
                .param("resolved", decision.resolvedEventId())
                .param("mention", decision.unresolvedMentionId())
                .param("side", decision.unresolvedSide())
                .param("admissible", literal(decision.admissibleEventIds()))
                .param("fingerprint", decision.fingerprint())
                .param("version", version)
                .update();
        publish(
                current.id(),
                decision.propositionId(),
                decision.status(),
                decision.resolvedEventId(),
                decision.unresolvedMentionId(),
                decision.unresolvedSide(),
                decision.admissibleEventIds(),
                decision.fingerprint(),
                version,
                correlationId,
                causationId);
    }

    private void retire(Stored current, UUID correlationId, UUID causationId) {
        var version = current.version() + 1;
        jdbc.sql("""
                UPDATE event_relation_proposition_pending
                SET status = 'RETIRED', version = :version, updated_at = CURRENT_TIMESTAMP
                WHERE id = :id
                """).param("id", current.id()).param("version", version).update();
        var row = jdbc.sql("""
                SELECT proposition_id, resolved_event_id, unresolved_mention_id, unresolved_side, binding_fingerprint
                FROM event_relation_proposition_pending WHERE id = :id
                """)
                .param("id", current.id())
                .query((rs, number) -> new Retired(
                        rs.getObject("proposition_id", UUID.class),
                        rs.getObject("resolved_event_id", UUID.class),
                        rs.getObject("unresolved_mention_id", UUID.class),
                        rs.getString("unresolved_side"),
                        rs.getString("binding_fingerprint").strip()))
                .single();
        publish(
                current.id(),
                row.propositionId(),
                PendingPropositionBinding.RETIRED,
                row.resolvedEventId(),
                row.unresolvedMentionId(),
                row.unresolvedSide(),
                List.of(),
                row.fingerprint(),
                version,
                correlationId,
                causationId);
    }

    private void promote(Stored current, Promoted promoted, UUID correlationId, UUID causationId) {
        var version = current.version() + 1;
        jdbc.sql("""
                UPDATE event_relation_proposition_pending
                SET status='PROMOTED', admissible_event_ids='{}', binding_fingerprint=:fingerprint,
                    version=:version, updated_at=CURRENT_TIMESTAMP
                WHERE id=:id
                """)
                .param("id", current.id())
                .param("fingerprint", promoted.fingerprint())
                .param("version", version)
                .update();
        var row = jdbc.sql("""
                SELECT proposition_id,resolved_event_id,unresolved_mention_id,unresolved_side
                FROM event_relation_proposition_pending WHERE id=:id
                """)
                .param("id", current.id())
                .query((rs, number) -> new Retired(
                        rs.getObject("proposition_id", UUID.class),
                        rs.getObject("resolved_event_id", UUID.class),
                        rs.getObject("unresolved_mention_id", UUID.class),
                        rs.getString("unresolved_side"),
                        promoted.fingerprint()))
                .single();
        publish(
                current.id(),
                row.propositionId(),
                "PROMOTED",
                row.resolvedEventId(),
                row.unresolvedMentionId(),
                row.unresolvedSide(),
                List.of(),
                promoted.fingerprint(),
                version,
                correlationId,
                causationId);
    }

    private void publish(
            UUID bindingId,
            UUID propositionId,
            String status,
            UUID resolvedEventId,
            UUID unresolvedMentionId,
            String unresolvedSide,
            List<UUID> admissible,
            String fingerprint,
            long version,
            UUID correlationId,
            UUID causationId) {
        var message = new EventRelationPropositionPendingChanged(
                UUID.randomUUID(),
                bindingId,
                propositionId,
                status,
                resolvedEventId,
                unresolvedMentionId,
                unresolvedSide,
                admissible,
                fingerprint,
                version,
                correlationId,
                causationId,
                clock.instant(),
                EventRelationPropositionPendingChanged.CURRENT_SCHEMA_VERSION);
        jdbc.sql("""
                INSERT INTO outbox_events (
                    event_id, aggregate_type, aggregate_id, aggregate_version, event_type, topic,
                    partition_key, correlation_id, causation_id, schema_version, payload, status,
                    attempt_count, available_at, created_at
                ) VALUES (
                    :messageId, :aggregateType, :bindingId, :version, :eventType, :topic,
                    :partitionKey, :correlationId, :causationId, :schemaVersion, CAST(:payload AS JSONB),
                    'PENDING', 0, :createdAt, :createdAt
                )
                """)
                .param("messageId", message.messageId())
                .param("aggregateType", AGGREGATE_TYPE)
                .param("bindingId", bindingId)
                .param("version", version)
                .param("eventType", EventRelationPropositionPendingChanged.EVENT_TYPE)
                .param("topic", EventRelationPropositionPendingChanged.TOPIC)
                .param("partitionKey", resolvedEventId.toString())
                .param("correlationId", correlationId)
                .param("causationId", causationId)
                .param("schemaVersion", message.schemaVersion())
                .param("payload", objectMapper.writeValueAsString(message))
                .param("createdAt", message.occurredAt().atOffset(ZoneOffset.UTC))
                .update();
        publishOpenEndpointFact(
                propositionId,
                status,
                resolvedEventId,
                unresolvedMentionId,
                unresolvedSide,
                admissible,
                fingerprint,
                correlationId,
                causationId);
    }

    private void publishOpenEndpointFact(
            UUID propositionId,
            String status,
            UUID resolvedEventId,
            UUID unresolvedMentionId,
            String unresolvedSide,
            List<UUID> admissible,
            String fingerprint,
            UUID correlationId,
            UUID causationId) {
        var endpoints = jdbc.sql("""
                SELECT claim.cause_mention_id, claim.effect_mention_id,
                       COALESCE(cause.endpoint_version, 1) AS cause_version,
                       COALESCE(cause.material_fingerprint, cause_mention.mention_key) AS cause_fingerprint,
                       COALESCE(effect.endpoint_version, 1) AS effect_version,
                       COALESCE(effect.material_fingerprint, effect_mention.mention_key) AS effect_fingerprint,
                       cause_assignment.event_id AS cause_event_id,
                       effect_assignment.event_id AS effect_event_id
                FROM event_relation_claims claim
                JOIN event_mentions cause_mention ON cause_mention.id=claim.cause_mention_id
                JOIN event_mentions effect_mention ON effect_mention.id=claim.effect_mention_id
                LEFT JOIN event_relation_proposition_endpoints cause
                  ON cause.proposition_id=claim.id AND cause.side='CAUSE' AND cause.current
                LEFT JOIN event_relation_proposition_endpoints effect
                  ON effect.proposition_id=claim.id AND effect.side='EFFECT' AND effect.current
                LEFT JOIN event_mention_assignments cause_assignment
                  ON cause_assignment.mention_id=claim.cause_mention_id AND cause_assignment.active
                LEFT JOIN event_mention_assignments effect_assignment
                  ON effect_assignment.mention_id=claim.effect_mention_id AND effect_assignment.active
                WHERE claim.id=:id
                """)
                .param("id", propositionId)
                .query((row, number) -> new EndpointRows(
                        row.getObject("cause_mention_id", UUID.class), row.getObject("effect_mention_id", UUID.class),
                        row.getLong("cause_version"),
                                row.getString("cause_fingerprint").strip(),
                        row.getLong("effect_version"),
                                row.getString("effect_fingerprint").strip(),
                        row.getObject("cause_event_id", UUID.class), row.getObject("effect_event_id", UUID.class)))
                .single();
        var unresolvedCause = "CAUSE".equals(unresolvedSide);
        var promoted = "PROMOTED".equals(status);
        var sourceEvent = promoted ? endpoints.causeEventId() : unresolvedCause ? null : resolvedEventId;
        var targetEvent = promoted ? endpoints.effectEventId() : unresolvedCause ? resolvedEventId : null;
        if (promoted && (sourceEvent == null || targetEvent == null || sourceEvent.equals(targetEvent))) {
            throw new IllegalStateException("promoted proposition requires two distinct current Events");
        }
        var source = reference(
                endpoints.causeMentionId(), endpoints.causeVersion(), endpoints.causeFingerprint(), sourceEvent);
        var target = reference(
                endpoints.effectMentionId(), endpoints.effectVersion(), endpoints.effectFingerprint(), targetEvent);
        if (!promoted
                && ((unresolvedCause && !source.endpointId().equals(unresolvedMentionId))
                        || (!unresolvedCause && !target.endpointId().equals(unresolvedMentionId)))) {
            throw new IllegalStateException("pending proposition unresolved endpoint does not match claim");
        }
        var lifecycle = openLifecycle.next(propositionId);
        var changed = new OpenCausalPropositionChanged(
                UUID.randomUUID(),
                lifecycle.bindingId(),
                propositionId,
                status,
                source,
                target,
                admissible,
                fingerprint,
                lifecycle.value(),
                correlationId,
                causationId,
                clock.instant(),
                OpenCausalPropositionChanged.CURRENT_SCHEMA_VERSION);
        jdbc.sql("""
                INSERT INTO outbox_events (
                    event_id, aggregate_type, aggregate_id, aggregate_version, event_type, topic,
                    partition_key, correlation_id, causation_id, schema_version, payload, status,
                    attempt_count, available_at, created_at
                ) VALUES (
                    :messageId, :aggregateType, :bindingId, :version, :eventType, :topic,
                    :partitionKey, :correlationId, :causationId, :schemaVersion, CAST(:payload AS JSONB),
                    'PENDING', 0, :createdAt, :createdAt)
                """)
                .param("messageId", changed.messageId())
                .param("aggregateType", AGGREGATE_TYPE)
                .param("bindingId", lifecycle.bindingId())
                .param("version", lifecycle.value())
                .param("eventType", OpenCausalPropositionChanged.EVENT_TYPE)
                .param("topic", OpenCausalPropositionChanged.TOPIC)
                .param("partitionKey", lifecycle.bindingId().toString())
                .param("correlationId", correlationId)
                .param("causationId", causationId)
                .param("schemaVersion", changed.schemaVersion())
                .param("payload", objectMapper.writeValueAsString(changed))
                .param("createdAt", changed.occurredAt().atOffset(ZoneOffset.UTC))
                .update();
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

    private static String literal(List<UUID> ids) {
        return ids.stream()
                .map(UUID::toString)
                .reduce((left, right) -> left + "," + right)
                .map(value -> "{" + value + "}")
                .orElse("{}");
    }

    private record OpenClaim(
            UUID propositionId, UUID causeMentionId, UUID effectMentionId, UUID causeEventId, UUID effectEventId) {}

    private record Stored(UUID id, UUID propositionId, String status, String fingerprint, long version) {}

    private record Retired(
            UUID propositionId,
            UUID resolvedEventId,
            UUID unresolvedMentionId,
            String unresolvedSide,
            String fingerprint) {}

    private record EndpointRows(
            UUID causeMentionId,
            UUID effectMentionId,
            long causeVersion,
            String causeFingerprint,
            long effectVersion,
            String effectFingerprint,
            UUID causeEventId,
            UUID effectEventId) {}

    private record Promoted(UUID causeEventId, UUID effectEventId, String fingerprint) {}
}
