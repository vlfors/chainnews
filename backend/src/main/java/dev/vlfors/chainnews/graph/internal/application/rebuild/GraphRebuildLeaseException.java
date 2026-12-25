package dev.vlfors.chainnews.graph.internal.application.rebuild;

/** Another rebuild holds the lease, or this run's lease was taken over. */
public class GraphRebuildLeaseException extends RuntimeException {
    public GraphRebuildLeaseException(String message) {
        super(message);
    }
}
