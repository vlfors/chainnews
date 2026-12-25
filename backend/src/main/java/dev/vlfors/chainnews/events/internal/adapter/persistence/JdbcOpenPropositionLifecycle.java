package dev.vlfors.chainnews.events.internal.adapter.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** One identity and version sequence across both-pending, partial and promoted endpoint states. */
final class JdbcOpenPropositionLifecycle {
    private final JdbcClient jdbc;

    JdbcOpenPropositionLifecycle(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Version next(UUID propositionId) {
        var bindingId =
                UUID.nameUUIDFromBytes(("causal-open-both-v1|" + propositionId).getBytes(StandardCharsets.UTF_8));
        return jdbc.sql("""
                INSERT INTO event_relation_open_proposition_lifecycle(
                    proposition_id,binding_id,lifecycle_version,updated_at)
                VALUES (:proposition,:binding,1,CURRENT_TIMESTAMP)
                ON CONFLICT (proposition_id) DO UPDATE
                SET lifecycle_version=event_relation_open_proposition_lifecycle.lifecycle_version + 1,
                    updated_at=CURRENT_TIMESTAMP
                RETURNING binding_id,lifecycle_version
                """)
                .param("proposition", propositionId)
                .param("binding", bindingId)
                .query((row, number) ->
                        new Version(row.getObject("binding_id", UUID.class), row.getLong("lifecycle_version")))
                .single();
    }

    record Version(UUID bindingId, long value) {}
}
