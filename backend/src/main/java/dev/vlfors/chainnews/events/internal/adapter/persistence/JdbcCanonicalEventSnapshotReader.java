package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.port.CanonicalEventSnapshotReader;
import dev.vlfors.chainnews.events.internal.application.resolution.time.NormalizedEventTime;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.CanonicalEventSnapshot;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.EventConsistencyStatus;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.EventLifecycleStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Reads canonical constraints and membership versions in one MVCC statement. */
@Repository
class JdbcCanonicalEventSnapshotReader implements CanonicalEventSnapshotReader {

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    JdbcCanonicalEventSnapshotReader(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    @Override
    public Map<UUID, CanonicalEventSnapshot> findAllById(Collection<UUID> eventIds) {
        Objects.requireNonNull(eventIds, "eventIds must not be null");
        var uniqueIds = new LinkedHashSet<UUID>();
        for (var eventId : eventIds) {
            uniqueIds.add(Objects.requireNonNull(eventId, "eventIds must not contain null"));
        }
        if (uniqueIds.isEmpty()) {
            return Map.of();
        }

        var rows = jdbcClient
                .sql("""
                        SELECT id,
                               canonical_type,
                               raw_type_label,
                               classification_state,
                               classification_version,
                               canonical_constraints::text AS constraints,
                               membership_version,
                               consistency_status,
                               lifecycle_status
                        FROM events
                        WHERE id IN (:eventIds)
                        ORDER BY id
                        """)
                .param("eventIds", uniqueIds)
                .query((row, rowNumber) -> {
                    var constraints = readConstraints(row.getString("constraints"));
                    return new CanonicalEventSnapshot(
                            row.getObject("id", UUID.class),
                            eventType(row.getString("canonical_type")),
                            constraints.time(),
                            constraints.identities(),
                            row.getLong("membership_version"),
                            EventConsistencyStatus.valueOf(row.getString("consistency_status")),
                            EventLifecycleStatus.valueOf(row.getString("lifecycle_status")),
                            row.getString("raw_type_label"),
                            row.getString("classification_state"),
                            row.getLong("classification_version"));
                })
                .list();

        var result = new LinkedHashMap<UUID, CanonicalEventSnapshot>();
        for (var row : rows) {
            if (result.put(row.eventId(), row) != null) {
                throw new IllegalStateException("Duplicate canonical Event snapshot: " + row.eventId());
            }
        }
        return Map.copyOf(result);
    }

    private StoredCanonicalConstraints readConstraints(String json) {
        try {
            return objectMapper.readValue(json, StoredCanonicalConstraints.class);
        } catch (RuntimeException exception) {
            throw new IllegalStateException("Stored canonical Event contains invalid constraints JSON", exception);
        }
    }

    private static EventType eventType(String value) {
        return value == null ? null : EventType.valueOf(value);
    }

    private record StoredCanonicalConstraints(
            String schemaVersion,
            String aggregationVersion,
            Integer sourceMentionCount,
            NormalizedEventTime time,
            ConfirmedIdentityFacts identities,
            String lifecycleStatus,
            List<String> conflicts) {

        private StoredCanonicalConstraints {
            if (schemaVersion == null || schemaVersion.isBlank()) {
                throw new IllegalArgumentException("canonical constraints schemaVersion must not be blank");
            }
            Objects.requireNonNull(time, "canonical constraints time is missing");
            Objects.requireNonNull(identities, "canonical constraints identities are missing");
            conflicts = conflicts == null ? List.of() : List.copyOf(conflicts);
        }
    }
}
