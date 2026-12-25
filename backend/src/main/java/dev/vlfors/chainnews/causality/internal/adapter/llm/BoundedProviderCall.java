package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderCallException;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Enforces an outer wall-clock deadline around a provider call.
 *
 * <p>The transport timeout remains the first line of defence. This guard is deliberately outside
 * Spring AI so a transport implementation that does not honour its configured timeout cannot pin
 * the single causality scheduler. A timed-out virtual thread is interrupted and its late result is
 * discarded; the application workflow owns the bounded retry and exponential backoff.</p>
 */
final class BoundedProviderCall {
    private final Duration timeout;

    BoundedProviderCall(Duration timeout) {
        this.timeout = Objects.requireNonNull(timeout);
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("provider call timeout must be positive");
        }
    }

    <T> T invoke(Callable<T> call) {
        var future = new FutureTask<>(call);
        var worker = Thread.ofVirtual().name("causal-provider-call").start(future);
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeoutFailure) {
            future.cancel(true);
            worker.interrupt();
            throw new ProviderCallException("provider call exceeded hard timeout " + timeout, timeoutFailure);
        } catch (InterruptedException interrupted) {
            future.cancel(true);
            worker.interrupt();
            Thread.currentThread().interrupt();
            throw new ProviderCallException("provider call interrupted", interrupted);
        } catch (ExecutionException failed) {
            var cause = failed.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw new ProviderCallException("provider call failed", cause);
        }
    }
}
