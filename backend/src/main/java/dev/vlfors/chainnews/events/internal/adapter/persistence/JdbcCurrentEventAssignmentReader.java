package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.assignments.CurrentEventAssignmentReader;
import dev.vlfors.chainnews.events.assignments.EventAssignmentState;
import dev.vlfors.chainnews.events.assignments.EventMentionAssignment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcCurrentEventAssignmentReader implements CurrentEventAssignmentReader {
    private final JdbcClient jdbc;

    JdbcCurrentEventAssignmentReader(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Map<UUID, EventMentionAssignment> findCurrent(Collection<UUID> mentionIds) {
        if (mentionIds == null || mentionIds.isEmpty()) return Map.of();
        var result = new LinkedHashMap<UUID, EventMentionAssignment>();
        jdbc.sql("""
                        SELECT mention_id, assignment_version, state, event_id, reason_code,
                               policy_version, material_fingerprint, created_at
                        FROM event_mention_assignment_versions
                        WHERE current AND mention_id IN (:mentionIds)
                        ORDER BY mention_id
                        """)
                .param("mentionIds", mentionIds)
                .query((row, number) -> new EventMentionAssignment(
                        row.getObject("mention_id", UUID.class),
                        row.getLong("assignment_version"),
                        EventAssignmentState.valueOf(row.getString("state")),
                        Optional.ofNullable(row.getObject("event_id", UUID.class)),
                        row.getString("reason_code"),
                        row.getString("policy_version"),
                        row.getString("material_fingerprint").strip(),
                        row.getTimestamp("created_at").toInstant()))
                .list()
                .forEach(item -> result.put(item.mentionId(), item));
        return Map.copyOf(result);
    }
}
