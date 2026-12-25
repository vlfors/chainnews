package dev.vlfors.chainnews.candidates.internal.adapter.configuration;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateDirtyTargetStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.core.annotation.Order;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import tools.jackson.databind.ObjectMapper;

@Component
@Order(10)
@ConditionalOnProperty(prefix = "chainnews.candidates", name = "enabled", havingValue = "true", matchIfMissing = true)
class CandidateConfigurationActivator implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(CandidateConfigurationActivator.class);
    private static final int SWEEP_BATCH = 250;
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final CandidateConfigurationSnapshot local;
    private final CandidateDirtyTargetStore dirtyTargets;
    private final TransactionTemplate transactions;
    private final CandidateWorkerGate gate;

    CandidateConfigurationActivator(
            JdbcClient jdbc,
            ObjectMapper objectMapper,
            CandidateConfigurationSnapshot local,
            CandidateDirtyTargetStore dirtyTargets,
            TransactionTemplate transactions,
            CandidateWorkerGate gate) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.local = local;
        this.dirtyTargets = dirtyTargets;
        this.transactions = transactions;
        this.gate = gate;
    }

    /**
     * Activation commits first; the sweep then runs page by page without holding the config lock.
     * A fenced pod keeps running its other modules but never admits the candidate worker or sweeps.
     */
    @Override
    public void run(ApplicationArguments args) {
        var decision = transactions.execute(status -> activateOrVerify());
        if (decision == CandidateConfigurationDecision.REJECT_OLDER
                || decision == CandidateConfigurationDecision.REJECT_MISMATCH) {
            gate.fence();
            log.warn(
                    "candidate worker fenced at startup decision={} localGeneration={} localFingerprint={}",
                    decision,
                    local.configGeneration(),
                    local.configFingerprint());
            return;
        }
        gate.admit();
        dirtyTargets.sweepUnapplied(local.configFingerprint().value(), SWEEP_BATCH);
    }

    private CandidateConfigurationDecision activateOrVerify() {
        ensureConfigurationRow();
        var current = jdbc.sql("""
                SELECT config_generation, config_fingerprint, config_snapshot->>'canonicalValue' AS canonical_value
                FROM candidate_configuration_state WHERE singleton FOR UPDATE
                """)
                .query((row, number) -> new Current(
                        row.getLong("config_generation"),
                        row.getString("config_fingerprint").strip(),
                        row.getString("canonical_value")))
                .single();
        var decision = CandidateConfigurationDecision.of(
                local.configGeneration(), local.configFingerprint().value(),
                current.generation(), current.fingerprint());
        switch (decision) {
            case INSERT -> throw new IllegalStateException("candidate configuration row was not initialized");
            case REJECT_OLDER, REJECT_MISMATCH, UNCHANGED -> {}
            case ACTIVATE -> {
                var stored = current.canonicalValue();
                if (stored != null && CandidateConfigurationDecision.policyConflict(stored, local.canonicalValue())) {
                    throw new IllegalStateException("same candidate policy version has a different content digest");
                }
                activate();
            }
        }
        return decision;
    }

    /** Concurrent first starters converge on one row before applying generation rules. */
    private void ensureConfigurationRow() {
        jdbc.sql("""
                INSERT INTO candidate_configuration_state (
                    singleton, config_generation, config_fingerprint, config_snapshot
                ) VALUES (TRUE, :generation, :fingerprint, CAST(:snapshot AS JSONB))
                ON CONFLICT (singleton) DO NOTHING
                """)
                .param("generation", local.configGeneration())
                .param("fingerprint", local.configFingerprint().value())
                .param("snapshot", objectMapper.valueToTree(local).toString())
                .update();
    }

    private void activate() {
        jdbc.sql("""
                UPDATE candidate_configuration_state SET config_generation = :generation,
                    config_fingerprint = :fingerprint, config_snapshot = CAST(:snapshot AS JSONB),
                    activated_at = CURRENT_TIMESTAMP WHERE singleton
                """)
                .param("generation", local.configGeneration())
                .param("fingerprint", local.configFingerprint().value())
                .param("snapshot", objectMapper.valueToTree(local).toString())
                .update();
    }

    private record Current(long generation, String fingerprint, String canonicalValue) {}
}
