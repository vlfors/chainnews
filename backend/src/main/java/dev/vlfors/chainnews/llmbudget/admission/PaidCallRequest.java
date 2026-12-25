package dev.vlfors.chainnews.llmbudget.admission;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;

/** Stable identity and conservative input exposure for one physical provider attempt. */
public record PaidCallRequest(
        PaidCallStage stage,
        String workId,
        int semanticAttempt,
        int providerAttempt,
        String kind,
        String provider,
        String model,
        long reservedInputTokens) {
    public PaidCallRequest {
        Objects.requireNonNull(stage, "stage must not be null");
        workId = text(workId, "workId", 256);
        kind = text(kind, "kind", 64);
        provider = text(provider, "provider", 64).toLowerCase(Locale.ROOT);
        model = text(model, "model", 256);
        if (semanticAttempt < 1 || providerAttempt < 1) {
            throw new IllegalArgumentException("attempt numbers must be positive");
        }
        if (reservedInputTokens < 0) {
            throw new IllegalArgumentException("reservedInputTokens must not be negative");
        }
    }

    /** UTF-8 bytes are a conservative tokenizer-independent upper bound for ordinary BPE tokenizers. */
    public static long inputUpperBound(String... parts) {
        long total = 0;
        for (var part : parts) {
            if (part == null) continue;
            total = Math.addExact(total, part.getBytes(StandardCharsets.UTF_8).length);
        }
        return total;
    }

    private static String text(String value, String name, int maximum) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        var normalized = value.strip();
        if (normalized.length() > maximum) throw new IllegalArgumentException(name + " is too long");
        return normalized;
    }
}
