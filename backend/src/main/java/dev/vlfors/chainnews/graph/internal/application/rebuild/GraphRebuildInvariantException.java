package dev.vlfors.chainnews.graph.internal.application.rebuild;

/** The rebuilt graph does not match what the exports delivered; it must not become READY. */
public class GraphRebuildInvariantException extends RuntimeException {
    public GraphRebuildInvariantException(String message) {
        super(message);
    }
}
