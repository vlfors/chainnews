package dev.vlfors.chainnews.events.internal.adapter.entity;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

@Component
class JdbcEntityRelationWriter implements EntityRelationWriter {
    private final JdbcClient jdbc;

    JdbcEntityRelationWriter(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void register(UUID fromEntityId, UUID toEntityId, String relationType) {
        jdbc.sql("""
                INSERT INTO entity_relations (id, from_entity_id, to_entity_id, relation_type, source)
                VALUES (:id, :from, :to, :type, 'CATALOG')
                ON CONFLICT (from_entity_id, to_entity_id, relation_type) DO NOTHING
                """)
                .param(
                        "id",
                        UUID.nameUUIDFromBytes((relationType + ":" + fromEntityId + ":" + toEntityId)
                                .getBytes(StandardCharsets.UTF_8)))
                .param("from", fromEntityId)
                .param("to", toEntityId)
                .param("type", relationType)
                .update();
    }

    @Override
    public void registerIdentifier(UUID entityId, String scheme, String venue, String value) {
        jdbc.sql("""
                INSERT INTO entity_identifiers (id, entity_id, scheme, venue, value, source)
                VALUES (:id, :entityId, :scheme, :venue, :value, 'CATALOG')
                ON CONFLICT (scheme, venue, value) DO NOTHING
                """)
                .param(
                        "id",
                        UUID.nameUUIDFromBytes((scheme + ":" + venue + ":" + value).getBytes(StandardCharsets.UTF_8)))
                .param("entityId", entityId)
                .param("scheme", scheme)
                .param("venue", venue)
                .param("value", value)
                .update();
    }
}
