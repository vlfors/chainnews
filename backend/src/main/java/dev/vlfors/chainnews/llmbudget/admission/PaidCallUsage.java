package dev.vlfors.chainnews.llmbudget.admission;

/** Provider-reported usage. Null means unavailable, never zero. */
public record PaidCallUsage(Long inputTokens, Long outputTokens, Long cachedInputTokens, String providerRequestId) {
    public PaidCallUsage(Long inputTokens, Long outputTokens, Long cachedInputTokens) {
        this(inputTokens, outputTokens, cachedInputTokens, null);
    }

    public PaidCallUsage {
        requireNonNegative(inputTokens, "inputTokens");
        requireNonNegative(outputTokens, "outputTokens");
        requireNonNegative(cachedInputTokens, "cachedInputTokens");
        if (cachedInputTokens != null && inputTokens != null && cachedInputTokens > inputTokens) {
            throw new IllegalArgumentException("cachedInputTokens must not exceed inputTokens");
        }
        if (providerRequestId != null) {
            providerRequestId = providerRequestId.strip();
            if (providerRequestId.isEmpty()) providerRequestId = null;
            else if (providerRequestId.length() > 256)
                throw new IllegalArgumentException("providerRequestId is too long");
        }
    }

    public static PaidCallUsage inputOnly(Long inputTokens) {
        return new PaidCallUsage(inputTokens, 0L, 0L);
    }

    public boolean complete() {
        return inputTokens != null && outputTokens != null && cachedInputTokens != null;
    }

    private static void requireNonNegative(Long value, String name) {
        if (value != null && value < 0) throw new IllegalArgumentException(name + " must not be negative");
    }
}
