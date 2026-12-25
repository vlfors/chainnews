package dev.vlfors.chainnews.graph.internal.application.projection;

/** Online projection is paused (rebuild running or failed); the message must wait, never be dead-lettered. */
public class GraphProjectionNotReadyException extends RuntimeException {
    public GraphProjectionNotReadyException(String readiness) {
        super("graph projection is not ready for online mutations: " + readiness);
    }
}
