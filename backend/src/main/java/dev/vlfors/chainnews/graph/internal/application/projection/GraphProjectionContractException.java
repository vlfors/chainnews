package dev.vlfors.chainnews.graph.internal.application.projection;

/** Permanent upstream/projection contract failure; must not be retried indefinitely. */
public class GraphProjectionContractException extends RuntimeException {
    public GraphProjectionContractException(String message) {
        super(message);
    }
}
