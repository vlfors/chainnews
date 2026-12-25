package dev.vlfors.chainnews.causality.internal.application.port;

import java.util.function.Supplier;

/** Transaction boundary owned by the adapter layer; provider calls always run outside it. */
public interface CausalityTransactions {
    <T> T inTransaction(Supplier<T> work);

    default void run(Runnable work) {
        inTransaction(() -> {
            work.run();
            return null;
        });
    }
}
