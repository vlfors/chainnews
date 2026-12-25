package dev.vlfors.chainnews.candidates.internal.adapter.configuration;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Admits the candidate worker only after this pod verified or activated its configuration
 * generation. A fenced pod (older generation, or the same generation with another
 * fingerprint) never runs the worker again and reports itself as not ready.
 */
@Component("candidateConfiguration")
public class CandidateWorkerGate implements HealthIndicator {
    private volatile State state = State.PENDING;

    public boolean admitted() {
        return state == State.ADMITTED;
    }

    public boolean fenced() {
        return state == State.FENCED;
    }

    public void admit() {
        if (state == State.PENDING) state = State.ADMITTED;
    }

    public void fence() {
        state = State.FENCED;
    }

    @Override
    public Health health() {
        return state == State.FENCED
                ? Health.outOfService()
                        .withDetail("reason", "candidate configuration generation is fenced")
                        .build()
                : Health.up().withDetail("state", state.name()).build();
    }

    private enum State {
        PENDING,
        ADMITTED,
        FENCED
    }
}
