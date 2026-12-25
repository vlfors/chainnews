package dev.vlfors.chainnews.validation.internal.application.port;

import java.util.function.Supplier;

/** Transaction boundary owned by application use cases. */
public interface ValidationTransactions {
    <T> T inTransaction(Supplier<T> work);
}
