package dev.vlfors.chainnews.graph.internal.application.projection;

/** Retryable: a relation arrived before its Event endpoint was projected (expected ordering lag). */
public class GraphEndpointMissingException extends IllegalStateException {
    public GraphEndpointMissingException(String message) {
        super(message);
    }
}
