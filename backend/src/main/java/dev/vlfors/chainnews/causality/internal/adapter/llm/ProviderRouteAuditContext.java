package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewRequest;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallStage;

import java.util.Objects;
import java.util.function.Supplier;

/** Synchronous call scope that links provider failover attempts to the durable review request. */
final class ProviderRouteAuditContext {
    private static final ThreadLocal<Context> CURRENT = new ThreadLocal<>();

    private ProviderRouteAuditContext() {}

    static Context current() {
        return CURRENT.get();
    }

    static <T> T call(ModelReviewRequest request, String promptVersion, Supplier<T> action) {
        return call(
                request,
                promptVersion,
                request.requestId().toString(),
                1,
                "REVIEW",
                request.nextTier() == CausalModelTier.TERRA ? PaidCallStage.TERRA : PaidCallStage.SOL,
                action);
    }

    static <T> T call(
            ModelReviewRequest request,
            String promptVersion,
            String budgetWorkId,
            int workflowAttempt,
            String kind,
            PaidCallStage stage,
            Supplier<T> action) {
        var previous = CURRENT.get();
        CURRENT.set(new Context(
                request,
                requireText(promptVersion),
                requireText(budgetWorkId),
                workflowAttempt,
                requireText(kind),
                Objects.requireNonNull(stage)));
        try {
            return action.get();
        } finally {
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        }
    }

    private static String requireText(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("promptVersion must not be blank");
        return value;
    }

    record Context(
            ModelReviewRequest request,
            String promptVersion,
            String budgetWorkId,
            int workflowAttempt,
            String kind,
            PaidCallStage stage) {
        Context {
            if (workflowAttempt < 1) throw new IllegalArgumentException("workflowAttempt must be positive");
        }
    }
}
