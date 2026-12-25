package dev.vlfors.chainnews.graph.internal.adapter.persistence;

import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionHealth;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.TreeMap;

@Component
public class JdbcGraphProjectionHealth implements GraphProjectionHealth {
    private final JdbcClient jdbc;

    public JdbcGraphProjectionHealth(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Snapshot snapshot() {
        var state = jdbc.sql("SELECT readiness, last_success_at FROM graph_projection_state WHERE singleton")
                .query((row, n) ->
                        new State(row.getString("readiness"), row.getObject("last_success_at", OffsetDateTime.class)))
                .single();
        var pending = new TreeMap<String, Long>();
        jdbc.sql("""
                SELECT aggregate_type, count(*) AS pending FROM graph_projection_inbox
                WHERE status IN ('RECEIVED','RETRY') GROUP BY aggregate_type
                """)
                .query((row, n) -> pending.put(row.getString("aggregate_type"), row.getLong("pending")))
                .list();
        var oldest = jdbc.sql("""
                SELECT min(received_at) FROM graph_projection_inbox WHERE status IN ('RECEIVED','RETRY')
                """)
                .query(OffsetDateTime.class)
                .optional()
                .map(OffsetDateTime::toInstant)
                .orElse(null);
        return new Snapshot(state.readiness(), instant(state.lastSuccessAt()), pending, oldest);
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }

    private record State(String readiness, OffsetDateTime lastSuccessAt) {}
}
