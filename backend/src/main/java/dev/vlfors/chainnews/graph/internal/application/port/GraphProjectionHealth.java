package dev.vlfors.chainnews.graph.internal.application.port;

import java.time.Instant;
import java.util.Map;

/** Framework-free readiness/freshness view for query and operational adapters. */
public interface GraphProjectionHealth {
    Snapshot snapshot();

    record Snapshot(String readiness, Instant lastSuccessAt, Map<String, Long> pending, Instant oldestPendingAt) {
        public Snapshot {
            pending = Map.copyOf(pending);
        }

        public boolean ready() {
            return "READY".equals(readiness);
        }
    }
}
