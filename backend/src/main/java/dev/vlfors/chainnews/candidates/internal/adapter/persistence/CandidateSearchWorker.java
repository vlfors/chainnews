package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.adapter.configuration.CandidateConfigurationSnapshot;
import dev.vlfors.chainnews.candidates.internal.adapter.configuration.CandidateWorkerGate;
import dev.vlfors.chainnews.candidates.internal.application.generation.GenerateCandidateTarget;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateDirtyTargetStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSearchTelemetry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Component
@ConditionalOnProperty(prefix = "chainnews.candidates", name = "enabled", havingValue = "true", matchIfMissing = true)
class CandidateSearchWorker {
    private static final Logger log = LoggerFactory.getLogger(CandidateSearchWorker.class);

    private final CandidateDirtyTargetStore dirtyTargets;
    private final GenerateCandidateTarget generator;
    private final CandidateConfigurationSnapshot config;
    private final TransactionTemplate transactions;
    private final CandidateSearchTelemetry telemetry;
    private final CandidateWorkerGate gate;

    CandidateSearchWorker(
            CandidateDirtyTargetStore dirtyTargets,
            GenerateCandidateTarget generator,
            CandidateConfigurationSnapshot config,
            TransactionTemplate transactions,
            CandidateSearchTelemetry telemetry,
            CandidateWorkerGate gate) {
        this.dirtyTargets = dirtyTargets;
        this.generator = generator;
        this.config = config;
        this.transactions = transactions;
        this.telemetry = telemetry;
        this.gate = gate;
    }

    /** Runs only after startup verified the configuration generation and never after fencing. */
    @Scheduled(fixedDelayString = "${chainnews.candidates.worker-delay:PT1S}")
    void run() {
        if (!config.properties().enabled() || !gate.admitted()) return;
        for (var target : dirtyTargets.claim(10)) process(target);
    }

    private void process(CandidateDirtyTargetStore.DirtyTarget target) {
        try {
            transactions.executeWithoutResult(status -> {
                generator.execute(target.targetEventId(), target.dirtyRevision());
                dirtyTargets.processed(
                        target.targetEventId(),
                        target.dirtyRevision(),
                        config.configGeneration(),
                        config.configFingerprint().value());
            });
        } catch (CandidateWorkerFencedException fenced) {
            gate.fence();
            dirtyTargets.release(target.targetEventId(), target.dirtyRevision());
            telemetry.fencedWorker();
            log.info("candidate worker fenced targetId={} revision={}", target.targetEventId(), target.dirtyRevision());
        } catch (RuntimeException failure) {
            var classified = DirtyTargetFailure.classify(failure);
            telemetry.searchRun("FAILED");
            log.warn(
                    "candidate search failed targetId={} revision={} permanent={} code={}",
                    target.targetEventId(),
                    target.dirtyRevision(),
                    classified.permanent(),
                    classified.code());
            if (DirtyTargetFailure.exhausted(target.attemptCount(), classified)) {
                dirtyTargets.terminal(target.targetEventId(), target.dirtyRevision(), classified.code());
            } else {
                dirtyTargets.failed(target.targetEventId(), target.dirtyRevision(), classified.code());
            }
        }
    }
}
