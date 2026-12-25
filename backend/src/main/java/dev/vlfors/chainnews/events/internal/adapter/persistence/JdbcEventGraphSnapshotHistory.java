package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshot;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.Optional;
import java.util.UUID;

/** Append-only exact detail behind the versioned graph notification contract. */
@Component
public class JdbcEventGraphSnapshotHistory {
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    public JdbcEventGraphSnapshotHistory(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public void record(EventGraphSnapshot snapshot) {
        jdbc.sql("""
                INSERT INTO event_graph_snapshot_history(
                    event_id, snapshot_version, snapshot_fingerprint, snapshot)
                VALUES (:eventId, :version, :fingerprint, CAST(:snapshot AS JSONB))
                ON CONFLICT (event_id, snapshot_version) DO NOTHING
                """)
                .param("eventId", snapshot.event().eventId())
                .param("version", snapshot.snapshotVersion())
                .param("fingerprint", snapshot.snapshotFingerprint())
                .param("snapshot", mapper.writeValueAsString(snapshot))
                .update();
        var stored = jdbc.sql("""
                SELECT snapshot_fingerprint FROM event_graph_snapshot_history
                WHERE event_id=:eventId AND snapshot_version=:version
                """)
                .param("eventId", snapshot.event().eventId())
                .param("version", snapshot.snapshotVersion())
                .query(String.class)
                .single();
        if (!stored.equals(snapshot.snapshotFingerprint())) {
            throw new IllegalStateException("equal Event snapshot version has a different fingerprint");
        }
    }

    public Optional<EventGraphSnapshot> find(UUID eventId, long version) {
        return jdbc.sql("""
                SELECT snapshot::text FROM event_graph_snapshot_history
                WHERE event_id=:eventId AND snapshot_version=:version
                """)
                .param("eventId", eventId)
                .param("version", version)
                .query(String.class)
                .optional()
                .map(json -> mapper.readValue(json, EventGraphSnapshot.class));
    }
}
