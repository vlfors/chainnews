package dev.vlfors.chainnews.events.internal.application.port;

/** Counts unresolved-mention retrieval attempts. Labels are a closed set. */
public interface ResolutionRetrievalTelemetry {

    ResolutionRetrievalTelemetry NONE = new ResolutionRetrievalTelemetry() {
        @Override
        public void attempted() {}

        @Override
        public void succeeded() {}

        @Override
        public void retryableFailed() {}

        @Override
        public void exhausted() {}
    };

    void attempted();

    void succeeded();

    void retryableFailed();

    void exhausted();
}
