package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.application.port.EntityRelationReader;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;

/** REL-65: asset-family check over catalog relations (one hop or two hops through a common entity). */
@Repository
class JdbcEntityRelationReader implements EntityRelationReader {
    private final JdbcClient jdbc;

    JdbcEntityRelationReader(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean related(Collection<UUID> left, Collection<UUID> right) {
        if (left.isEmpty() || right.isEmpty()) return false;
        return jdbc.sql("""
                WITH edge AS (
                    SELECT from_entity_id AS a, to_entity_id AS b FROM entity_relations
                    WHERE relation_type IN ('UNDERLYING_ASSET_OF', 'ISSUER_OF')
                    UNION ALL
                    SELECT to_entity_id, from_entity_id FROM entity_relations
                    WHERE relation_type IN ('UNDERLYING_ASSET_OF', 'ISSUER_OF'))
                SELECT EXISTS (
                    SELECT 1 FROM edge WHERE a IN (:left) AND b IN (:right)
                    UNION ALL
                    SELECT 1 FROM edge first JOIN edge second ON second.a = first.b
                    WHERE first.a IN (:left) AND second.b IN (:right) AND second.b <> first.a)
                """)
                .param("left", Set.copyOf(left))
                .param("right", Set.copyOf(right))
                .query(Boolean.class)
                .single();
    }
}
