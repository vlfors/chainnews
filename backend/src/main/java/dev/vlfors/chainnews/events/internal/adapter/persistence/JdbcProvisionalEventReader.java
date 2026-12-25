package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.application.port.ProvisionalEventReader;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcProvisionalEventReader implements ProvisionalEventReader {
    private final JdbcClient jdbc;

    JdbcProvisionalEventReader(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<UUID> provisionalMembers(UUID eventId, int maxMembers) {
        return jdbc.sql("""
                WITH members AS (
                    SELECT mention_id FROM event_mention_assignments WHERE event_id = :eventId AND active)
                SELECT member.mention_id FROM members member
                WHERE (SELECT count(*) FROM members) <= :maxMembers
                  AND EXISTS (SELECT 1 FROM event_resolution_decisions founding
                              WHERE founding.resolved_event_id = :eventId
                                AND founding.outcome = 'CREATE_NEW'
                                AND founding.reason IN ('NO_CANDIDATES', 'ALL_CANDIDATES_REJECTED',
                                    'FIRST_SEEN_INCOMPLETE', 'NO_ADMISSIBLE_CANDIDATE_PROVISIONAL',
                                    'FIRST_SEEN_UNKNOWN_CLASSIFICATION'))
                ORDER BY member.mention_id
                """)
                .param("eventId", eventId)
                .param("maxMembers", maxMembers)
                .query(UUID.class)
                .list();
    }

    @Override
    public Optional<UUID> activeEventOf(UUID mentionId) {
        return jdbc.sql("SELECT event_id FROM event_mention_assignments WHERE mention_id = :mentionId AND active")
                .param("mentionId", mentionId)
                .query(UUID.class)
                .optional();
    }
}
