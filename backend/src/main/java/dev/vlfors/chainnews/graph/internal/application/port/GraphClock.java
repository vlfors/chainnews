package dev.vlfors.chainnews.graph.internal.application.port;

import java.time.Instant;

@FunctionalInterface
public interface GraphClock {
    Instant now();
}
