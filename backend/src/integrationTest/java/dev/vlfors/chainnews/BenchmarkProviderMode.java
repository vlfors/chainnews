package dev.vlfors.chainnews;

/** Which model transport a benchmark run is allowed to use. */
enum BenchmarkProviderMode {
    LIVE_OPENROUTER,
    SCRIPTED;

    static BenchmarkProviderMode parse(String value) {
        try {
            return valueOf(value.trim());
        } catch (IllegalArgumentException | NullPointerException failure) {
            throw new IllegalArgumentException("benchmark provider must be LIVE_OPENROUTER or SCRIPTED");
        }
    }
}
