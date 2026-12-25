package dev.vlfors.chainnews.validation.internal.adapter.persistence;

import dev.vlfors.chainnews.validation.acceptedrelations.PublishedChainReader;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcPublishedChainReader implements PublishedChainReader {

    private static final int MAX_BATCH = 256;
    private static final String FETCH = """
            WITH candidates AS MATERIALIZED (
                SELECT version.path_id, version.path_version, %s AS first_published_at
                FROM public_causal_chain_versions version
                JOIN mediated_causal_paths path USING (path_id, path_version)
                %s
                WHERE path.status = 'ACTIVE' AND %s IS NOT NULL
                  AND version.step_count = (
                      SELECT count(*)
                      FROM public_causal_chain_live_legs live
                      WHERE live.path_id = version.path_id AND live.path_version = version.path_version
                  )
                  %s
                ORDER BY %s DESC, version.path_id DESC
                LIMIT :limit
            )
            SELECT candidate.*, ARRAY(
                SELECT member.event_id FROM public_causal_chain_members member
                WHERE member.path_id = candidate.path_id AND member.path_version = candidate.path_version
                ORDER BY member.position
            ) AS event_ids, (
                SELECT coalesce(jsonb_agg(DISTINCT jsonb_build_object(
                    'mentionId', proof.mention_id, 'articleId', proof.article_id, 'eventId', proof.event_id
                )), '[]'::jsonb)
                FROM public_causal_chain_evidence proof
                WHERE proof.path_id = candidate.path_id AND proof.path_version = candidate.path_version
            )::text AS evidence
            FROM candidates candidate
            ORDER BY candidate.first_published_at DESC, candidate.path_id DESC
            """;

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    JdbcPublishedChainReader(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public List<Chain> list(
            UUID sourceEventId,
            UUID targetEventId,
            UUID participantId,
            ParticipationRole role,
            Position after,
            int maxRows) {
        if (maxRows < 1 || maxRows > MAX_BATCH || role != null && participantId == null) {
            throw new IllegalArgumentException("invalid chain catalogue request");
        }
        var filters = new StringBuilder();
        var parameters = new LinkedHashMap<String, Object>();
        var from = "";
        var order = "version.first_published_at";
        if (participantId != null) {
            from = "JOIN public_causal_chain_members participant USING (path_id, path_version)";
            order = "participant.first_published_at";
            filters.append(" AND participant.event_id = :participant");
            parameters.put("participant", participantId);
        }
        if (role != null) {
            filters.append(" AND participant.role = :role");
            parameters.put("role", role.name());
        }
        if (sourceEventId != null) {
            filters.append(" AND version.source_event_id = :source");
            parameters.put("source", sourceEventId);
        }
        if (targetEventId != null) {
            filters.append(" AND version.target_event_id = :target");
            parameters.put("target", targetEventId);
        }
        if (after != null) {
            filters.append(" AND (").append(order).append(", version.path_id) < (:afterAt, :afterId)");
            parameters.put("afterAt", after.firstPublishedAt().atOffset(ZoneOffset.UTC));
            parameters.put("afterId", after.chainId());
        }
        parameters.put("limit", maxRows);
        return jdbc.sql(FETCH.formatted(order, from, order, filters, order))
                .params(parameters)
                .query((row, number) -> chain(row))
                .list();
    }

    @Override
    public Optional<Chain> find(UUID chainId) {
        var published = "version.first_published_at";
        return jdbc.sql(FETCH.formatted(published, "", published, "AND version.path_id = :id", published))
                .param("id", chainId)
                .param("limit", 1)
                .query((row, number) -> chain(row))
                .optional();
    }

    private Chain chain(ResultSet row) throws SQLException {
        var events = row.getArray("event_ids");
        try {
            return new Chain(
                    row.getObject("path_id", UUID.class),
                    row.getLong("path_version"),
                    row.getObject("first_published_at", OffsetDateTime.class).toInstant(),
                    List.of((UUID[]) events.getArray()),
                    List.of(json.readValue(row.getString("evidence"), Evidence[].class)));
        } finally {
            events.free();
        }
    }
}
