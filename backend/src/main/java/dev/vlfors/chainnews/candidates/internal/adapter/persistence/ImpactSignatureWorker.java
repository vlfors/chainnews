package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.adapter.configuration.CandidateSearchProperties;
import dev.vlfors.chainnews.candidates.internal.adapter.configuration.CandidateWorkerGate;
import dev.vlfors.chainnews.candidates.internal.application.generation.ImpactOntology;
import dev.vlfors.chainnews.candidates.internal.application.generation.ImpactSignatureBudget;
import dev.vlfors.chainnews.candidates.internal.application.generation.ImpactSignatureJobs;
import dev.vlfors.chainnews.candidates.internal.application.generation.ImpactSignatureRefresh;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateEventFactsStore;
import dev.vlfors.chainnews.candidates.internal.application.port.ImpactSignatureGenerator;
import dev.vlfors.chainnews.candidates.internal.application.port.ImpactSignatureStore;
import dev.vlfors.chainnews.candidates.internal.domain.CausalSignature;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.UUID;

/**
 * REL-79: claims signature jobs and calls the generator outside the database transaction.
 * The flag default is off, so this loop does nothing until impact/exposure is enabled.
 */
@Component
@ConditionalOnProperty(prefix = "chainnews.candidates", name = "enabled", havingValue = "true", matchIfMissing = true)
class ImpactSignatureWorker {
    private static final Logger log = LoggerFactory.getLogger(ImpactSignatureWorker.class);
    private final ImpactSignatureStore signatures;
    private final CandidateEventFactsStore facts;
    private final ImpactSignatureGenerator generator;
    private final CandidateSearchProperties properties;
    private final TransactionTemplate transactions;
    private final CandidateWorkerGate gate;
    private final JdbcClient jdbc;

    ImpactSignatureWorker(
            ImpactSignatureStore signatures,
            CandidateEventFactsStore facts,
            ImpactSignatureGenerator generator,
            CandidateSearchProperties properties,
            TransactionTemplate transactions,
            CandidateWorkerGate gate,
            JdbcClient jdbc) {
        this.signatures = signatures;
        this.facts = facts;
        this.generator = generator;
        this.properties = properties;
        this.transactions = transactions;
        this.gate = gate;
        this.jdbc = jdbc;
    }

    @Scheduled(fixedDelayString = "${chainnews.candidates.worker-delay:PT1S}")
    void run() {
        if (!properties.impactExposureEnabled() || !gate.admitted()) return;
        var claimed = transactions.execute(status -> signatures.claim(5));
        if (claimed == null) return;
        for (var job : claimed) {
            var current = facts.find(job.eventId()).orElse(null);
            var jobKey = current == null
                    ? null
                    : ImpactOntology.jobFingerprint(current.fingerprint().value());
            if (current == null || !jobKey.equals(job.factsFingerprint())) {
                transactions.executeWithoutResult(
                        status -> signatures.finish(job.eventId(), job.role(), job.factsFingerprint(), "FAILED"));
                continue;
            }
            try {
                var decided = ImpactSignatureRefresh.decide(
                        current, job.role(), null, "PENDING", generator, properties.impactExposureDailyBudgetUsd());
                if (decided.isEmpty()) {
                    transactions.executeWithoutResult(
                            status -> signatures.finish(job.eventId(), job.role(), jobKey, "SUCCESS"));
                    continue;
                }
                var signature = decided.orElseThrow().signature();
                transactions.executeWithoutResult(status -> {
                    signatures.save(signature);
                    if (!signatures.finish(job.eventId(), job.role(), jobKey, "SUCCESS")) return;
                    List<UUID> overlapping = signature.role() == CausalSignature.Role.IMPACT
                            ? signatures.exposureTargets(signature, properties.impactExposureTopN())
                            : List.of();
                    for (var target : ImpactSignatureRefresh.affected(signature, overlapping)) {
                        JdbcCandidateEventFactsStore.markDirtyAfterImpactBatch(jdbc, target);
                    }
                });
            } catch (ImpactSignatureBudget.Exhausted exhausted) {
                transactions.executeWithoutResult(
                        status -> signatures.finish(job.eventId(), job.role(), jobKey, "BUDGET_BLOCKED"));
            } catch (RuntimeException failed) {
                var outcome = ImpactSignatureJobs.failure(job.attemptCount());
                log.warn(
                        "impact signature outcome={} eventId={} role={} attempt={} failureType={}",
                        outcome,
                        job.eventId(),
                        job.role(),
                        job.attemptCount(),
                        failed.getClass().getSimpleName());
                transactions.executeWithoutResult(
                        status -> signatures.finish(job.eventId(), job.role(), jobKey, outcome));
            }
        }
    }
}
