package dev.vlfors.chainnews.causality.internal.adapter.configuration;

import dev.vlfors.chainnews.causality.internal.application.analysis.FinalizeCausalPath;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessCausalPathLeg;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessCausalPathPlanning;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
        prefix = "chainnews.causality.mediated-path-orchestration",
        name = "enabled",
        havingValue = "true")
class CausalPathWorker {
    private static final Logger log = LoggerFactory.getLogger(CausalPathWorker.class);
    private final ProcessCausalPathPlanning planning;
    private final ProcessCausalPathLeg legs;
    private final FinalizeCausalPath finalization;
    private final CausalPathOrchestrationProperties properties;

    CausalPathWorker(
            ProcessCausalPathPlanning planning,
            ProcessCausalPathLeg legs,
            FinalizeCausalPath finalization,
            CausalPathOrchestrationProperties properties) {
        this.planning = planning;
        this.legs = legs;
        this.finalization = finalization;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${chainnews.causality.mediated-path-orchestration.worker-delay:PT1S}")
    void dispatch() {
        try {
            for (int i = 0; i < properties.maxCyclesPerTick(); i++)
                if (planning.runOnce() == ProcessCausalPathPlanning.Outcome.IDLE) break;
            for (int i = 0; i < properties.maxCyclesPerTick(); i++)
                if (legs.runOnce() == ProcessCausalPathLeg.Outcome.IDLE) break;
            for (int i = 0; i < properties.maxCyclesPerTick(); i++)
                if (finalization.runOnce() == FinalizeCausalPath.Outcome.IDLE) break;
        } catch (RuntimeException failure) {
            log.warn(
                    "mediated causal path cycle failed error={}",
                    failure.getClass().getSimpleName());
        }
    }
}
