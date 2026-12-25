package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.relationclaims.EventRelationPropositionLinkChanged;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * REL-68: projects positive semantic propositions onto canonical Events and publishes
 * {@code event-relation-proposition.changed.v2}. A mention that did not resolve, a denial,
 * and a sentence the extractor did not present as an explanation never become an active link.
 * This does not accept a relation.
 */
@Repository
class JdbcEventRelationPropositionLinks {
    static final String AGGREGATE_TYPE = "EVENT_RELATION_PROPOSITION_LINK";

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    JdbcEventRelationPropositionLinks(JdbcClient jdbc, ObjectMapper objectMapper, Clock clock) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    void refresh(Collection<UUID> eventIds, UUID correlationId, UUID causationId) {
        if (eventIds.isEmpty()) return;
        var ids = List.copyOf(eventIds);
        var desired = desired(ids);
        var existing = existing(ids);
        for (var link : existing.values()) {
            if (!desired.containsKey(link.pair()) && !"REMOVED".equals(link.status())) {
                write(link, removed(link.pair()), correlationId, causationId);
            }
        }
        for (var link : desired.values()) {
            var current = existing.get(link.pair());
            if (current == null) insert(link, correlationId, causationId);
            else if (!current.fingerprint().equals(link.fingerprint()))
                write(current, link, correlationId, causationId);
        }
    }

    private Map<Pair, Desired> desired(List<UUID> ids) {
        var rows = jdbc.sql("""
                SELECT claim.id, cause.event_id AS cause_event_id, effect.event_id AS effect_event_id
                FROM event_relation_claims claim
                JOIN event_mention_assignments cause
                  ON cause.mention_id = claim.cause_mention_id AND cause.active
                JOIN event_mention_assignments effect
                  ON effect.mention_id = claim.effect_mention_id AND effect.active
                WHERE claim.contract_version = 2
                  AND claim.author_presents_as_explanation
                  AND claim.polarity = 'SUPPORTS'
                  AND NOT claim.negated
                  AND (cause.event_id IN (:ids) OR effect.event_id IN (:ids))
                  AND NOT EXISTS (
                      SELECT 1 FROM event_extraction_run_supersessions supersession
                      WHERE supersession.superseded_run_id = claim.extraction_run_id
                  )
                ORDER BY claim.id
                """)
                .param("ids", ids)
                .query((row, number) -> new Row(
                        row.getObject("id", UUID.class),
                        new Pair(
                                row.getObject("cause_event_id", UUID.class),
                                row.getObject("effect_event_id", UUID.class))))
                .list();
        var grouped = new LinkedHashMap<Pair, List<UUID>>();
        for (var row : rows) {
            if (row.pair().isSelf()) continue;
            grouped.computeIfAbsent(row.pair(), key -> new ArrayList<>()).add(row.id());
        }
        var result = new LinkedHashMap<Pair, Desired>();
        grouped.forEach((pair, propositionIds) -> {
            var idsSorted = List.copyOf(new TreeSet<>(propositionIds));
            result.put(pair, new Desired(pair, "ACTIVE", idsSorted, fingerprint("ACTIVE", idsSorted)));
        });
        return result;
    }

    private Map<Pair, Stored> existing(List<UUID> ids) {
        var result = new LinkedHashMap<Pair, Stored>();
        jdbc.sql("""
                SELECT id, cause_event_id, effect_event_id, status, link_fingerprint, version
                FROM event_relation_proposition_links
                WHERE cause_event_id IN (:ids) OR effect_event_id IN (:ids)
                """)
                .param("ids", ids)
                .query((row, number) -> new Stored(
                        row.getObject("id", UUID.class),
                        new Pair(
                                row.getObject("cause_event_id", UUID.class),
                                row.getObject("effect_event_id", UUID.class)),
                        row.getString("status"),
                        row.getString("link_fingerprint").strip(),
                        row.getLong("version")))
                .list()
                .forEach(link -> result.put(link.pair(), link));
        return result;
    }

    private void insert(Desired link, UUID correlationId, UUID causationId) {
        var id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO event_relation_proposition_links (
                    id, cause_event_id, effect_event_id, status, proposition_ids, positive_count,
                    link_fingerprint, version, contract_version
                ) VALUES (
                    :id, :cause, :effect, :status, CAST(:ids AS UUID[]), :positiveCount, :fingerprint, 1, 2
                )
                """)
                .param("id", id)
                .param("cause", link.pair().cause())
                .param("effect", link.pair().effect())
                .param("status", link.status())
                .param("ids", literal(link.propositionIds()))
                .param("positiveCount", link.propositionIds().size())
                .param("fingerprint", link.fingerprint())
                .update();
        publish(id, link, 1, correlationId, causationId);
    }

    private void write(Stored current, Desired link, UUID correlationId, UUID causationId) {
        var version = current.version() + 1;
        jdbc.sql("""
                UPDATE event_relation_proposition_links
                SET status = :status, proposition_ids = CAST(:ids AS UUID[]), positive_count = :positiveCount,
                    link_fingerprint = :fingerprint, version = :version, updated_at = CURRENT_TIMESTAMP
                WHERE id = :id
                """)
                .param("id", current.id())
                .param("status", link.status())
                .param("ids", literal(link.propositionIds()))
                .param("positiveCount", link.propositionIds().size())
                .param("fingerprint", link.fingerprint())
                .param("version", version)
                .update();
        if ("ACTIVE".equals(link.status()) || "ACTIVE".equals(current.status())) {
            publish(current.id(), link, version, correlationId, causationId);
        }
    }

    private void publish(UUID linkId, Desired link, long version, UUID correlationId, UUID causationId) {
        var active = "ACTIVE".equals(link.status());
        var message = new EventRelationPropositionLinkChanged(
                UUID.randomUUID(),
                linkId,
                link.pair().cause(),
                link.pair().effect(),
                version,
                active
                        ? EventRelationPropositionLinkChanged.Status.ACTIVE
                        : EventRelationPropositionLinkChanged.Status.REMOVED,
                active ? link.propositionIds() : List.of(),
                active ? link.propositionIds().size() : 0,
                link.fingerprint(),
                correlationId,
                causationId,
                clock.instant(),
                EventRelationPropositionLinkChanged.CURRENT_SCHEMA_VERSION);
        jdbc.sql("""
                INSERT INTO outbox_events (
                    event_id, aggregate_type, aggregate_id, aggregate_version, event_type, topic,
                    partition_key, correlation_id, causation_id, schema_version, payload, status,
                    attempt_count, available_at, created_at
                ) VALUES (
                    :messageId, :aggregateType, :linkId, :version, :eventType, :topic,
                    :partitionKey, :correlationId, :causationId, :schemaVersion, CAST(:payload AS JSONB),
                    'PENDING', 0, :createdAt, :createdAt
                )
                """)
                .param("messageId", message.messageId())
                .param("aggregateType", AGGREGATE_TYPE)
                .param("linkId", linkId)
                .param("version", version)
                .param("eventType", EventRelationPropositionLinkChanged.EVENT_TYPE)
                .param("topic", EventRelationPropositionLinkChanged.TOPIC)
                .param("partitionKey", link.pair().effect().toString())
                .param("correlationId", correlationId)
                .param("causationId", causationId)
                .param("schemaVersion", message.schemaVersion())
                .param("payload", objectMapper.writeValueAsString(message))
                .param("createdAt", message.occurredAt().atOffset(ZoneOffset.UTC))
                .update();
    }

    private static Desired removed(Pair pair) {
        return new Desired(pair, "REMOVED", List.of(), fingerprint("REMOVED", List.of()));
    }

    private static String literal(List<UUID> ids) {
        return ids.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
    }

    private static String fingerprint(String status, List<UUID> ids) {
        var canonical = "proposition-link-v2|" + status + "|"
                + ids.stream().map(UUID::toString).collect(Collectors.joining(","));
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private record Pair(UUID cause, UUID effect) {
        boolean isSelf() {
            return cause.equals(effect);
        }
    }

    private record Row(UUID id, Pair pair) {}

    private record Desired(Pair pair, String status, List<UUID> propositionIds, String fingerprint) {}

    private record Stored(UUID id, Pair pair, String status, String fingerprint, long version) {}
}
