package dev.vlfors.chainnews.events.internal.application.port;

/**
 * Provider-reported token usage of one or more model calls (REL-32). A part the provider did not report is
 * {@code null}; adding usages keeps a part unknown only when every addend left it unknown.
 */
public record ModelTokenUsage(Integer inputTokens, Integer outputTokens, Integer cachedInputTokens) {

    public ModelTokenUsage {
        requireNonNegative(inputTokens, "inputTokens");
        requireNonNegative(outputTokens, "outputTokens");
        requireNonNegative(cachedInputTokens, "cachedInputTokens");
    }

    public static ModelTokenUsage plus(ModelTokenUsage left, ModelTokenUsage right) {
        if (left == null) return right;
        if (right == null) return left;
        return new ModelTokenUsage(
                sum(left.inputTokens, right.inputTokens),
                sum(left.outputTokens, right.outputTokens),
                sum(left.cachedInputTokens, right.cachedInputTokens));
    }

    private static Integer sum(Integer left, Integer right) {
        if (left == null) return right;
        if (right == null) return left;
        return left + right;
    }

    private static void requireNonNegative(Integer value, String name) {
        if (value != null && value < 0) throw new IllegalArgumentException(name + " must not be negative");
    }
}
