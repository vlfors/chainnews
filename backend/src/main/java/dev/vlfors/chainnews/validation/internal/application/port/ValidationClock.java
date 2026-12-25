package dev.vlfors.chainnews.validation.internal.application.port;

import java.time.Instant;

public interface ValidationClock {
    Instant now();
}
