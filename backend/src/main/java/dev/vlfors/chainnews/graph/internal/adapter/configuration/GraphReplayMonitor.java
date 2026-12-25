package dev.vlfors.chainnews.graph.internal.adapter.configuration;

import dev.vlfors.chainnews.graph.internal.adapter.observability.GraphProjectionTelemetry;
import dev.vlfors.chainnews.graph.internal.application.rebuild.FinishGraphReplay;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Turns a REPLAYING rebuild READY once the online projector has consumed the queued messages. */
@Component
class GraphReplayMonitor {
    private static final Logger log = LoggerFactory.getLogger(GraphReplayMonitor.class);
    private final FinishGraphReplay finish;
    private final GraphProjectionTelemetry telemetry;

    GraphReplayMonitor(FinishGraphReplay finish, GraphProjectionTelemetry telemetry) {
        this.finish = finish;
        this.telemetry = telemetry;
    }

    @Scheduled(fixedDelayString = "${chainnews.graph.rebuild.replay-check-delay:PT5S}")
    void check() {
        try {
            var outcome = finish.check();
            switch (outcome.status()) {
                case READY -> {
                    telemetry.replay("READY");
                    log.info("Graph replay caught up; projection is READY");
                }
                case REPLAYING -> log.debug("Graph replay pending, {} messages remaining", outcome.remaining());
                case SUPERSEDED -> {
                    telemetry.replay("SUPERSEDED");
                    log.info("Graph replay superseded by a newer rebuild");
                }
                case IDLE -> {}
            }
        } catch (RuntimeException failure) {
            log.warn("Graph replay check failed; will retry: {}", failure.toString());
        }
    }
}
