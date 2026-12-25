package dev.vlfors.chainnews.llmbudget.admission;

import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

/** Public module-safe admission contract used immediately around a physical provider call. */
public interface PaidCallGate {
    boolean enabled();

    /** Idempotently counts an article in the active run before its first paid extraction. */
    default void registerArticle(String articleWorkId) {}

    <T> T call(PaidCallRequest request, Supplier<T> providerCall, Function<T, PaidCallUsage> usage);

    /** Supplies the output token limit used for the reservation, or null when no limit is imposed. */
    default <T> T callWithOutputLimit(
            PaidCallRequest request, Function<Integer, T> providerCall, Function<T, PaidCallUsage> usage) {
        Objects.requireNonNull(providerCall);
        return call(request, () -> providerCall.apply(null), usage);
    }

    static PaidCallGate disabled() {
        return Disabled.INSTANCE;
    }

    final class Disabled implements PaidCallGate {
        private static final Disabled INSTANCE = new Disabled();

        private Disabled() {}

        @Override
        public boolean enabled() {
            return false;
        }

        @Override
        public <T> T call(PaidCallRequest request, Supplier<T> providerCall, Function<T, PaidCallUsage> usage) {
            Objects.requireNonNull(request);
            Objects.requireNonNull(usage);
            return Objects.requireNonNull(providerCall).get();
        }
    }
}
