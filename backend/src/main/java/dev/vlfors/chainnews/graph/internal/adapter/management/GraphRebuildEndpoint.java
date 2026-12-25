package dev.vlfors.chainnews.graph.internal.adapter.management;

import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotExport;
import dev.vlfors.chainnews.graph.internal.adapter.observability.GraphProjectionTelemetry;
import dev.vlfors.chainnews.graph.internal.application.projection.GraphProjectionContractException;
import dev.vlfors.chainnews.graph.internal.application.rebuild.GraphRebuildInvariantException;
import dev.vlfors.chainnews.graph.internal.application.rebuild.GraphRebuildLeaseException;
import dev.vlfors.chainnews.graph.internal.application.rebuild.RebuildGraphProjection;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;

/**
 * Operator-only trigger for a controlled full rebuild ({@code POST /actuator/graphrebuild}). It is not
 * part of the public API and is not exposed over the web unless added to
 * {@code management.endpoints.web.exposure.include}. Runs synchronously.
 */
@Component
@Endpoint(id = "graphrebuild")
class GraphRebuildEndpoint {
    private final RebuildGraphProjection rebuild;
    private final GraphProjectionTelemetry telemetry;

    GraphRebuildEndpoint(RebuildGraphProjection rebuild, GraphProjectionTelemetry telemetry) {
        this.rebuild = rebuild;
        this.telemetry = telemetry;
    }

    @WriteOperation
    Map<String, Object> rebuild() {
        var started = System.nanoTime();
        var outcome = "FAILED";
        try {
            var result = rebuild.rebuild(EventGraphSnapshotExport.MAX_PAGE_SIZE);
            outcome = "REPLAYING";
            telemetry.rebuildItems("EVENTS", result.events());
            telemetry.rebuildItems("RELATIONS", result.relations());
            return Map.of("runId", result.runId(), "events", result.events(), "relations", result.relations());
        } catch (GraphRebuildLeaseException exception) {
            outcome = "LEASE";
            throw exception;
        } catch (GraphRebuildInvariantException exception) {
            outcome = "COUNT_MISMATCH";
            throw exception;
        } catch (GraphProjectionContractException exception) {
            outcome = "CONTRACT";
            throw exception;
        } finally {
            telemetry.rebuild(outcome, Duration.ofNanos(System.nanoTime() - started));
        }
    }
}
