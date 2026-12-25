package dev.vlfors.chainnews.llmbudget.internal.application;

import dev.vlfors.chainnews.llmbudget.admission.PaidCallRequest;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallUsage;
import dev.vlfors.chainnews.llmbudget.admission.PaidRunSnapshot;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

public interface BudgetRepository {
    PaidRunSnapshot start(UUID runId, String label, String actor, Instant now, BudgetManifest manifest);

    Optional<PaidRunSnapshot> current();

    Optional<PaidRunSnapshot> find(UUID runId);

    Optional<PaidRunSnapshot> findByLabel(String label);

    PaidRunSnapshot stop(UUID runId, String reason, String actor, Instant now);

    PaidRunSnapshot resume(UUID runId, String actor, Instant now);

    PaidRunSnapshot close(UUID runId, String actor, Instant now);

    PaidRunSnapshot reconcile(
            UUID runId,
            BigDecimal providerUsd,
            String actor,
            Instant now,
            BigDecimal absoluteTolerance,
            BigDecimal relativeTolerance);

    Decision registerArticle(String articleWorkId, Instant now);

    Reservation reserve(PaidCallRequest request, Instant now, LocalDate globalPeriod);

    Decision dispatch(UUID attemptId, Instant now);

    void settle(UUID attemptId, PaidCallUsage usage, Instant now);

    void outcomeUnknown(UUID attemptId, String failureCode, Instant now);

    int recoverExpired(Instant now, int limit);

    record Decision(boolean allowed, String reason) {
        public static Decision allow() {
            return new Decision(true, null);
        }

        public static Decision block(String reason) {
            return new Decision(false, reason);
        }
    }

    record Reservation(Decision decision, UUID attemptId, Integer maximumOutputTokens) {
        public static Reservation allow(UUID attemptId, int maximumOutputTokens) {
            return new Reservation(Decision.allow(), attemptId, maximumOutputTokens);
        }

        public static Reservation block(String reason) {
            return new Reservation(Decision.block(reason), null, null);
        }
    }
}
