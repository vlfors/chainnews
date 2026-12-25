package dev.vlfors.chainnews.causality.analysisresults;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** PostgreSQL-authoritative version/provenance ledger used during the Event-only compatibility migration. */
public interface CausalHypothesisLedger {
    Registration register(CausalHypothesisSnapshot snapshot, Instant registeredAt);

    Optional<CausalHypothesisSnapshot> current(UUID hypothesisId);

    record Registration(Outcome outcome, UUID hypothesisId, long hypothesisVersion, String paidWorkKey) {}

    enum Outcome {
        REGISTERED_NEW,
        REGISTERED_REUSE,
        REGISTERED_REPLAY,
        RECONCILE_SELF_PAIR,
        DUPLICATE
    }
}
