package dev.vlfors.chainnews.events.internal.adapter.llm;

/**
 * Default model of the shared {@code ChatModel}. Extraction, Luna analysis and Terra/Sol adjudication pass their
 * own model per call when configured; the default matters for whichever caller has no explicit route.
 */
final class DefaultChatModelRoute {
    /** SpEL condition: the provider is needed by extraction, by Luna analysis or by adjudication. */
    static final String NEEDED = "${chainnews.events.extraction.enabled:false}"
            + " or ${chainnews.causality.adjudication-enabled:false}"
            + " or '${chainnews.causality.standard-model-route:}'.trim() != ''";

    private DefaultChatModelRoute() {}

    /** Extraction model when extraction runs, else the Luna (standard) route, else the Terra route. */
    static String select(boolean extractionEnabled, String extractionModel, String standardRoute, String terraRoute) {
        var model = extractionEnabled
                ? text(extractionModel)
                : !text(standardRoute).isEmpty() ? text(standardRoute) : text(terraRoute);
        if (model.isEmpty()) {
            throw new IllegalStateException("no default chat model: set CHAINNEWS_EVENT_EXTRACTION_MODEL, "
                    + "CHAINNEWS_CAUSALITY_STANDARD_MODEL or CHAINNEWS_CAUSALITY_TERRA_MODEL");
        }
        return model;
    }

    private static String text(String value) {
        return value == null ? "" : value.strip();
    }
}
