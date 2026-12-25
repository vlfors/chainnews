package dev.vlfors.chainnews.causality.internal.application.port;

/** Reads or performs one independent final leg review through the configured review adapter. */
public interface MechanismLegReviewer {
    Result review(CausalPathWorkStore.Leg leg);

    sealed interface Result permits Result.Completed, Result.Pending {
        record Completed(CausalPathWorkStore.LegVerdict verdict) implements Result {}

        record Pending(String reason) implements Result {}
    }
}
