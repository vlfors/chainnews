package dev.vlfors.chainnews.llmbudget.internal.application;

import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallOutcomeUnknownException;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallRequest;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallStage;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallUsage;

import java.time.Clock;
import java.time.ZoneId;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

public final class DefaultPaidCallGate implements PaidCallGate {
    private final BudgetRepository repository;
    private final Clock clock;
    private final ZoneId periodZone;

    public DefaultPaidCallGate(BudgetRepository repository, Clock clock, ZoneId periodZone) {
        this.repository = Objects.requireNonNull(repository);
        this.clock = Objects.requireNonNull(clock);
        this.periodZone = Objects.requireNonNull(periodZone);
    }

    @Override
    public boolean enabled() {
        return true;
    }

    @Override
    public void registerArticle(String articleWorkId) {
        var decision = repository.registerArticle(articleWorkId, clock.instant());
        requireAllowed(decision);
    }

    @Override
    public <T> T call(PaidCallRequest request, Supplier<T> providerCall, Function<T, PaidCallUsage> usage) {
        Objects.requireNonNull(providerCall);
        return callWithOutputLimit(request, ignored -> providerCall.get(), usage);
    }

    @Override
    public <T> T callWithOutputLimit(
            PaidCallRequest request, Function<Integer, T> providerCall, Function<T, PaidCallUsage> usage) {
        Objects.requireNonNull(request);
        Objects.requireNonNull(providerCall);
        Objects.requireNonNull(usage);
        var now = clock.instant();
        var reservation =
                repository.reserve(request, now, now.atZone(periodZone).toLocalDate());
        requireCallAllowed(request, reservation.decision());
        var attemptId = reservation.attemptId();
        requireCallAllowed(request, repository.dispatch(attemptId, clock.instant()));
        T response;
        try {
            response = providerCall.apply(reservation.maximumOutputTokens());
        } catch (RuntimeException failure) {
            var failureCode = boundedFailureCode(failure);
            repository.outcomeUnknown(attemptId, failureCode, clock.instant());
            if (primaryExtraction(request)) throw new PaidCallOutcomeUnknownException(failureCode, failure);
            throw failure;
        }
        try {
            repository.settle(attemptId, usage.apply(response), clock.instant());
            return response;
        } catch (RuntimeException accountingFailure) {
            repository.outcomeUnknown(attemptId, "ACCOUNTING_FAILED", clock.instant());
            if (primaryExtraction(request)) {
                throw new PaidCallOutcomeUnknownException("ACCOUNTING_FAILED", accountingFailure);
            }
            throw accountingFailure;
        }
    }

    private static void requireAllowed(BudgetRepository.Decision decision) {
        if (!decision.allowed()) throw new PaidBudgetBlockedException(decision.reason());
    }

    private static void requireCallAllowed(PaidCallRequest request, BudgetRepository.Decision decision) {
        if (decision.allowed()) return;
        if (primaryExtraction(request) && "ATTEMPT_OUTCOME_UNKNOWN".equals(decision.reason())) {
            throw new PaidCallOutcomeUnknownException(decision.reason(), null);
        }
        if (decision.reason() != null && decision.reason().startsWith("ATTEMPT_")) {
            throw new IllegalStateException("paid call audit conflict: " + decision.reason());
        }
        throw new PaidBudgetBlockedException(decision.reason());
    }

    private static boolean primaryExtraction(PaidCallRequest request) {
        return request.stage() == PaidCallStage.EXTRACTION && "PRIMARY".equals(request.kind());
    }

    private static String boundedFailureCode(RuntimeException failure) {
        var code = failure.getClass()
                .getSimpleName()
                .replaceAll("[^A-Za-z0-9_]", "_")
                .toUpperCase();
        if (code.isBlank()) code = "PROVIDER_FAILED";
        return code.substring(0, Math.min(64, code.length()));
    }
}
