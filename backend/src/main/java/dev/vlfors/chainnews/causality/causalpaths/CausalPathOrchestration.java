package dev.vlfors.chainnews.causality.causalpaths;

import java.util.Optional;
import java.util.UUID;

/** Default-off production entry point shared by runtime and benchmark adapters. */
public interface CausalPathOrchestration {
    ScheduleOutcome schedule(CausalPathRequest request);

    Optional<CausalPathProgress> find(UUID jobId);

    enum ScheduleOutcome {
        SCHEDULED,
        DUPLICATE
    }
}
