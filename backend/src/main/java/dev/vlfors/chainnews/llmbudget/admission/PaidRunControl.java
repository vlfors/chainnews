package dev.vlfors.chainnews.llmbudget.admission;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

/** Operator/scheduler contract. Starting a run never enables causal edge publication. */
public interface PaidRunControl {
    PaidRunSnapshot start(String label, String actor);

    Optional<PaidRunSnapshot> current();

    Optional<PaidRunSnapshot> find(UUID runId);

    PaidRunSnapshot stop(UUID runId, String reason, String actor);

    PaidRunSnapshot resume(UUID runId, String actor);

    PaidRunSnapshot close(UUID runId, String actor);

    PaidRunSnapshot reconcile(UUID runId, BigDecimal providerUsd, String actor);
}
