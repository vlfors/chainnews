package dev.vlfors.chainnews.events.internal.application.embedding;

import dev.vlfors.chainnews.events.internal.application.normalization.NormalizedEventMention;
import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbeddingTestFixtures.normalizedMention;
import static org.assertj.core.api.Assertions.assertThat;

class EventMentionRepresentationBuilderTest {

    private final EventMentionRepresentationBuilder builder = new EventMentionRepresentationBuilder();

    @Test
    void buildsAStableCompactRepresentation() {
        var representation = builder.build(normalizedMention());

        assertThat(representation.version()).isEqualTo(EventMentionRepresentationBuilder.VERSION);
        assertThat(representation.hash()).matches("[0-9a-f]{64}");
        assertThat(representation.content()).isEqualTo("""
                type: ACQUISITION
                description: acme acquired beta
                modality: OCCURRED
                trigger: acquired
                participants:
                - BUYER: acme; resolution=RESOLVED; entity=40000000-0000-0000-0000-000000000004
                - TARGET: beta; resolution=RESOLVED; entity=50000000-0000-0000-0000-000000000005
                locations: <unknown>
                time-kind: EXACT
                time-granularity: DAY
                time-start: 2026-10-20T00:00:00Z
                time-end: 2026-10-21T00:00:00Z""");
    }

    @Test
    void argumentOrderDoesNotChangeTheVectorInput() {
        var original = normalizedMention();
        var reordered = new NormalizedEventMention(
                original.normalizationId(),
                original.mentionId(),
                original.descriptor(),
                original.normalizationHash(),
                original.eventType(),
                original.description(),
                original.modality(),
                original.trigger(),
                original.participants().reversed(),
                original.locations(),
                original.time());

        assertThat(builder.build(reordered)).isEqualTo(builder.build(original));
    }

    @Test
    void openTypeKeepsTheRawLabelAndClassificationStateInTheVectorInput() {
        var original = normalizedMention();
        var open = new NormalizedEventMention(
                original.normalizationId(),
                original.mentionId(),
                original.descriptor(),
                original.normalizationHash(),
                null,
                original.description(),
                original.modality(),
                original.trigger(),
                original.participants(),
                original.locations(),
                original.time(),
                "NET_OUTFLOW",
                "UNCLASSIFIED",
                3);

        assertThat(builder.build(open).content()).startsWith("""
                type: NET_OUTFLOW
                classification: UNCLASSIFIED
                description: acme acquired beta
                """);
    }
}
