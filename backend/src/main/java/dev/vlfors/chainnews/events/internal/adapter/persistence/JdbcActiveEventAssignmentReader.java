package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.application.port.ActiveEventAssignmentReader;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.ActiveAssignmentSnapshot;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Reads all active assignments with Event versions in one MVCC statement.
 *
 * <p><strong>Concurrency practice seam:</strong> one SQL statement gives every
 * requested row the same PostgreSQL statement snapshot. Final attach must
 * still use optimistic locking because an Event can change after this read.</p>
 */
@Repository
class JdbcActiveEventAssignmentReader implements ActiveEventAssignmentReader {

    private final JdbcClient jdbcClient;

    JdbcActiveEventAssignmentReader(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public Map<UUID, ActiveAssignmentSnapshot> findActiveForMentions(Collection<UUID> mentionIds) {
        Objects.requireNonNull(mentionIds, "mentionIds must not be null");
        var uniqueIds = new LinkedHashSet<UUID>();
        for (var mentionId : mentionIds) {
            uniqueIds.add(Objects.requireNonNull(mentionId, "mentionIds must not contain null"));
        }
        if (uniqueIds.isEmpty()) {
            return Map.of();
        }

        var rows = jdbcClient
                .sql("""
                        SELECT assignment.mention_id,
                               assignment.id AS assignment_id,
                               assignment.assignment_version,
                               assignment.event_id,
                               event.membership_version
                        FROM event_mention_assignments assignment
                        JOIN events event
                          ON event.id = assignment.event_id
                        WHERE assignment.active
                          AND assignment.mention_id IN (:mentionIds)
                        ORDER BY assignment.mention_id
                        """)
                .param("mentionIds", uniqueIds)
                .query((row, rowNumber) -> new ActiveAssignmentSnapshot(
                        row.getObject("mention_id", UUID.class),
                        row.getObject("assignment_id", UUID.class),
                        row.getLong("assignment_version"),
                        row.getObject("event_id", UUID.class),
                        row.getLong("membership_version")))
                .list();

        var result = new HashMap<UUID, ActiveAssignmentSnapshot>();
        for (var row : rows) {
            if (result.put(row.mentionId(), row) != null) {
                throw new IllegalStateException("Multiple active assignments found for mention " + row.mentionId());
            }
        }
        return Map.copyOf(result);
    }
}
