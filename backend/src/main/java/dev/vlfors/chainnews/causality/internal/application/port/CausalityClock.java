package dev.vlfors.chainnews.causality.internal.application.port;

import java.time.Instant;

public interface CausalityClock {
    Instant now();
}
