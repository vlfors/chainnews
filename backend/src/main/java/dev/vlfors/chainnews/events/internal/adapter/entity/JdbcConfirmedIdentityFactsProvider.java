package dev.vlfors.chainnews.events.internal.adapter.entity;

import dev.vlfors.chainnews.events.internal.application.entity.ResolveMentionEntities;
import dev.vlfors.chainnews.events.internal.application.normalization.NormalizeEventMention;
import dev.vlfors.chainnews.events.internal.application.port.ConfirmedIdentityFactsProvider;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/** Serializes resolution per mention and preserves provisional trust state. */
@Repository
class JdbcConfirmedIdentityFactsProvider implements ConfirmedIdentityFactsProvider {

    private final JdbcClient jdbcClient;
    private final ResolveMentionEntities resolver;
    private final NormalizeEventMention normalizer;

    JdbcConfirmedIdentityFactsProvider(
            JdbcClient jdbcClient, ResolveMentionEntities resolver, NormalizeEventMention normalizer) {
        this.jdbcClient = jdbcClient;
        this.resolver = resolver;
        this.normalizer = normalizer;
    }

    @Override
    @Transactional
    public ConfirmedIdentityFacts findForMention(UUID mentionId) {
        var lockKey = mentionId.getMostSignificantBits() ^ mentionId.getLeastSignificantBits();
        jdbcClient
                .sql("""
                        SELECT pg_advisory_xact_lock(CAST(:lockKey AS BIGINT))
                        """)
                .param("lockKey", lockKey)
                .query((row, rowNumber) -> Boolean.TRUE)
                .single();
        var entityResolutions = resolver.resolve(mentionId);
        normalizer.execute(mentionId, entityResolutions);
        return entityResolutions.confirmedIdentityFacts();
    }
}
