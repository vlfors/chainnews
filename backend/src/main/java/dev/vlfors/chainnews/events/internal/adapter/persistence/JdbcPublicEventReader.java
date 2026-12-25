package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.PublicEventReader;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Repository
class JdbcPublicEventReader implements PublicEventReader {

    private static final String PUBLIC_EVENT = """
            event.identity_status = 'CONFIRMED' AND event.consistency_status = 'CONSISTENT'
            """;
    private static final String VISIBLE_EVENT = PUBLIC_EVENT + """
              AND EXISTS (SELECT 1 FROM event_public_query_evidence evidence
                          WHERE evidence.event_id = event.id AND evidence.source_code IN (:sources))
            """;
    private static final String SEARCH_MATCHES = """
            WITH terms AS MATERIALIZED (
                SELECT term, quote_literal(term)::tsquery AS expression
                FROM unnest(tsvector_to_array(to_tsvector('simple', :query))) AS lexemes(term)
            ), matches AS (
                SELECT terms.term, event.id AS event_id
                FROM terms CROSS JOIN events event
                WHERE event.identity_status = 'CONFIRMED' AND event.consistency_status = 'CONSISTENT'
                  AND to_tsvector('simple', replace(coalesce(event.canonical_type, ''), '_', ' ')) @@ terms.expression
                UNION ALL
                SELECT terms.term, evidence.event_id
                FROM terms
                JOIN articles article ON to_tsvector('simple', left(article.title, 512)) @@ terms.expression
                JOIN event_public_query_evidence evidence ON evidence.article_id = article.id
                WHERE evidence.source_code IN (:sources)
                UNION ALL
                SELECT terms.term, reference.event_id
                FROM terms
                JOIN entities entity ON to_tsvector('simple', left(entity.canonical_name, 128)) @@ terms.expression
                JOIN event_public_query_entities reference ON reference.entity_id = entity.id
                WHERE entity.status = 'CANONICAL' AND reference.source_code IN (:sources)
                UNION ALL
                SELECT terms.term, reference.event_id
                FROM terms
                JOIN entity_aliases alias ON to_tsvector('simple', left(alias.alias, 128)) @@ terms.expression
                JOIN event_public_query_entities reference ON reference.entity_id = alias.entity_id
                WHERE alias.status = 'CONFIRMED' AND reference.source_code IN (:sources)
            ), matched_events AS (
                SELECT event_id FROM matches GROUP BY event_id
                HAVING count(DISTINCT term) = (SELECT count(*) FROM terms)
            )
            """;
    private static final String SEARCH_SELECT = """
            SELECT event.id, event.canonical_type, event.lifecycle_status, event.created_at,
                   time_data.start_at, time_data.end_at,
                   event.canonical_constraints #>> '{time,sourceGranularity}' AS precision
            FROM events event
            CROSS JOIN LATERAL (
                SELECT (event.canonical_constraints #>> '{time,interval,startInclusive}')::timestamptz AS start_at,
                       (event.canonical_constraints #>> '{time,interval,endExclusive}')::timestamptz AS end_at
            ) time_data
            WHERE
            """;

    private final JdbcClient jdbc;
    private final Set<String> sources;

    JdbcPublicEventReader(JdbcClient jdbc, @Value("${chainnews.query.public-sources:}") List<String> sources) {
        this.jdbc = jdbc;
        this.sources = Set.copyOf(sources.stream()
                .map(String::strip)
                .filter(source -> !source.isEmpty())
                .toList());
    }

    @Override
    public boolean validSearchTerms(String query) {
        return jdbc.sql("SELECT numnode(plainto_tsquery('simple', :query)) BETWEEN 1 AND 15")
                .param("query", query)
                .query(Boolean.class)
                .single();
    }

    @Override
    public List<Event> search(Search search, Position after, int maxRows) {
        if (maxRows < 1 || maxRows > 51) throw new IllegalArgumentException("maxRows must be between 1 and 51");
        if (sources.isEmpty()) return List.of();

        var sql = new StringBuilder();
        var parameters = new HashMap<String, Object>();
        parameters.put("sources", sources);
        parameters.put("maxRows", maxRows);
        if (search.query() != null) {
            sql.append(SEARCH_MATCHES);
            parameters.put("query", search.query());
        }
        sql.append(SEARCH_SELECT).append(VISIBLE_EVENT);
        if (search.query() != null) {
            sql.append(" AND event.id IN (SELECT event_id FROM matched_events)\n");
        }
        if (search.type() != null) {
            sql.append(" AND event.canonical_type = :type\n");
            parameters.put("type", search.type());
        }
        if (search.lifecycleStatus() != null) {
            sql.append(" AND event.lifecycle_status = :lifecycleStatus\n");
            parameters.put("lifecycleStatus", search.lifecycleStatus());
        }
        if (search.entityId() != null) {
            sql.append("""
                     AND EXISTS (SELECT 1 FROM event_public_query_entities reference
                                 WHERE reference.event_id = event.id AND reference.entity_id = :entityId
                                   AND reference.source_code IN (:sources))
                    """);
            parameters.put("entityId", search.entityId());
        }
        if (search.from() != null) {
            sql.append(" AND time_data.end_at > :fromAt AND time_data.start_at < :toAt\n");
            parameters.put("fromAt", search.from().atOffset(ZoneOffset.UTC));
            parameters.put("toAt", search.to().atOffset(ZoneOffset.UTC));
        }
        if (after != null) {
            sql.append(" AND (event.created_at, event.id) < (:afterAt, :afterId)\n");
            parameters.put("afterAt", after.createdAt().atOffset(ZoneOffset.UTC));
            parameters.put("afterId", after.eventId());
        }
        sql.append(" ORDER BY event.created_at DESC, event.id DESC LIMIT :maxRows");

        var rows = jdbc.sql(sql.toString())
                .params(parameters)
                .query((row, index) -> readEvent(row))
                .list();
        var ids = rows.stream().map(Event::eventId).toList();
        var entities = publicEntities(ids);
        return rows.stream()
                .map(row -> {
                    var primary = entities.getOrDefault(row.eventId(), List.of());
                    return new Event(
                            row.eventId(),
                            row.type(),
                            row.lifecycleStatus(),
                            row.occurredAt(),
                            displayLabel(row.type(), primary),
                            List.copyOf(primary),
                            row.createdAt());
                })
                .toList();
    }

    @Override
    public Set<UUID> visibleEvents(Set<UUID> ids) {
        if (ids.isEmpty() || sources.isEmpty()) return Set.of();
        return Set.copyOf(jdbc.sql("""
                SELECT event.id FROM events event WHERE event.id IN (:ids) AND
                """ + VISIBLE_EVENT)
                .param("ids", ids)
                .param("sources", sources)
                .query(UUID.class)
                .list());
    }

    @Override
    public Set<Evidence> publicEvidence(Set<Evidence> refs) {
        if (refs.isEmpty() || sources.isEmpty()) return Set.of();
        var mentionIds = refs.stream().map(Evidence::mentionId).distinct().toList();
        var result = new HashSet<Evidence>();
        jdbc.sql("""
                SELECT evidence.mention_id, evidence.article_id, evidence.event_id
                FROM event_public_query_evidence evidence
                JOIN events event ON event.id = evidence.event_id
                WHERE evidence.mention_id IN (:mentions) AND evidence.source_code IN (:sources) AND
                """ + PUBLIC_EVENT)
                .param("mentions", mentionIds)
                .param("sources", sources)
                .query((row, index) -> new Evidence(
                        row.getObject("mention_id", UUID.class),
                        row.getObject("article_id", UUID.class),
                        row.getObject("event_id", UUID.class)))
                .list()
                .forEach(evidence -> {
                    if (refs.contains(evidence)) result.add(evidence);
                    var unspecifiedEvent = new Evidence(evidence.mentionId(), evidence.articleId(), null);
                    if (refs.contains(unspecifiedEvent)) result.add(unspecifiedEvent);
                });
        return Set.copyOf(result);
    }

    private Map<UUID, List<Entity>> publicEntities(List<UUID> eventIds) {
        if (eventIds.isEmpty()) return Map.of();
        var result = new HashMap<UUID, List<Entity>>();
        jdbc.sql("""
                SELECT event.id AS event_id, entities.id, entities.name
                FROM events event
                CROSS JOIN LATERAL (
                    SELECT DISTINCT entity.id, left(entity.canonical_name, 128) AS name
                    FROM event_public_query_entities reference
                    JOIN entities entity ON entity.id = reference.entity_id
                    WHERE reference.event_id = event.id AND reference.source_code IN (:sources)
                    ORDER BY name, entity.id LIMIT 12
                ) entities
                WHERE event.id IN (:eventIds)
                ORDER BY event.id, entities.name, entities.id
                """)
                .param("sources", sources)
                .param("eventIds", eventIds)
                .query((row, index) -> Map.entry(
                        row.getObject("event_id", UUID.class),
                        new Entity(row.getObject("id", UUID.class), row.getString("name"))))
                .list()
                .forEach(entry -> result.computeIfAbsent(entry.getKey(), ignored -> new ArrayList<>())
                        .add(entry.getValue()));
        return result;
    }

    private static Event readEvent(ResultSet row) throws SQLException {
        var start = row.getObject("start_at", OffsetDateTime.class);
        var end = row.getObject("end_at", OffsetDateTime.class);
        var precision = row.getString("precision");
        var occurredAt =
                start == null || end == null ? null : new EventTime(start.toInstant(), end.toInstant(), precision);
        return new Event(
                row.getObject("id", UUID.class),
                row.getString("canonical_type"),
                row.getString("lifecycle_status"),
                occurredAt,
                null,
                List.of(),
                row.getObject("created_at", OffsetDateTime.class).toInstant());
    }

    private static String displayLabel(String type, List<Entity> entities) {
        if (type == null) return entities.isEmpty() ? null : entities.getFirst().displayName();
        var displayType = type.toLowerCase(Locale.ROOT).replace('_', ' ');
        return entities.isEmpty() ? displayType : entities.getFirst().displayName() + ": " + displayType;
    }
}
