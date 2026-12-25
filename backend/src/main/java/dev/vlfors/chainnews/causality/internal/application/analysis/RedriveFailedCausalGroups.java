package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTransactions;

import java.util.Objects;
import java.util.UUID;

/**
 * Operator recovery of causal analysis groups that ended FAILED after provider retries were exhausted. Replaces
 * manual SQL: the group and its failed pairs are requeued atomically and the regular worker analyses them again
 * (a paid Luna call). Calling it again finds nothing left to requeue.
 */
public final class RedriveFailedCausalGroups {
    public static final int MAX_LIMIT = 1_000;

    private final CausalAnalysisStore store;
    private final CausalityTransactions transactions;
    private final CausalityClock clock;

    public RedriveFailedCausalGroups(
            CausalAnalysisStore store, CausalityTransactions transactions, CausalityClock clock) {
        this.store = Objects.requireNonNull(store);
        this.transactions = Objects.requireNonNull(transactions);
        this.clock = Objects.requireNonNull(clock);
    }

    /** @param groupId one group, or {@code null} for the oldest {@code limit} failed groups */
    public int redrive(UUID groupId, int limit) {
        if (limit <= 0 || limit > MAX_LIMIT) throw new IllegalArgumentException("limit must be within 1.." + MAX_LIMIT);
        return transactions.inTransaction(() -> store.redriveFailedGroups(groupId, clock.now(), limit));
    }
}
