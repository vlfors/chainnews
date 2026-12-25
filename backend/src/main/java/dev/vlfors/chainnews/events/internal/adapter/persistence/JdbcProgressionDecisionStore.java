package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.application.extraction.ProgressionDecision;
import dev.vlfors.chainnews.events.internal.application.port.ProgressionDecisionStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.UUID;

/** Keeps the first decision per mention and policy version; replays are no-ops. */
@Repository
class JdbcProgressionDecisionStore implements ProgressionDecisionStore {

    private final JdbcClient jdbcClient;

    JdbcProgressionDecisionStore(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    @Transactional
    public void record(UUID mentionId, ProgressionDecision decision) {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        Objects.requireNonNull(decision, "decision must not be null");
        jdbcClient
                .sql("""
                        INSERT INTO event_mention_progression_decisions (
                            id,
                            mention_id,
                            policy_version,
                            disposition,
                            reason
                        )
                        VALUES (
                            :id,
                            :mentionId,
                            :policyVersion,
                            :disposition,
                            :reason
                        )
                        ON CONFLICT (mention_id, policy_version) DO NOTHING
                        """)
                .param("id", UUID.randomUUID())
                .param("mentionId", mentionId)
                .param("policyVersion", decision.policyVersion())
                .param("disposition", decision.disposition().name())
                .param("reason", decision.reason())
                .update();
    }
}
