package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegmenter;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractorMetadata;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

/**
 * Versions that make up the reproducible key of an extraction run, without
 * the immutable article content hash.
 */
record ExtractionFingerprint(
        String segmenterVersion, String extractorVersion, String promptVersion, String schemaVersion, String model) {

    ExtractionFingerprint {
        Objects.requireNonNull(segmenterVersion, "segmenterVersion must not be null");
        Objects.requireNonNull(extractorVersion, "extractorVersion must not be null");
        Objects.requireNonNull(promptVersion, "promptVersion must not be null");
        Objects.requireNonNull(schemaVersion, "schemaVersion must not be null");
        Objects.requireNonNull(model, "model must not be null");
    }

    static ExtractionFingerprint current(EventExtractorMetadata metadata) {
        return new ExtractionFingerprint(
                ArticleSegmenter.VERSION,
                metadata.adapterVersion(),
                metadata.promptVersion(),
                metadata.schemaVersion(),
                metadata.model());
    }

    String value() {
        return String.join("\n", segmenterVersion, extractorVersion, promptVersion, schemaVersion, model);
    }

    UUID id() {
        return UUID.nameUUIDFromBytes(value().getBytes(StandardCharsets.UTF_8));
    }
}
