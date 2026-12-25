package dev.vlfors.chainnews.events.internal.application.normalization;

import dev.vlfors.chainnews.events.internal.application.embedding.PersistedEventMention;
import dev.vlfors.chainnews.events.internal.application.entity.EntityResolutionStatus;
import dev.vlfors.chainnews.events.internal.application.entity.MentionEntityResolution;
import dev.vlfors.chainnews.events.internal.application.entity.MentionEntityResolutionBatch;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgument;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReference;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTime;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTimeKind;
import dev.vlfors.chainnews.events.internal.application.extraction.TimeGranularity;
import dev.vlfors.chainnews.events.internal.application.resolution.time.CanonicalTimeInterval;
import dev.vlfors.chainnews.events.internal.application.resolution.time.EventTimeNormalizer;
import dev.vlfors.chainnews.events.internal.application.resolution.time.PublicationContext;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class EventMentionNormalizerTest {

    private static final UUID MENTION_ID = new UUID(0, 1);
    private static final UUID RUN_ID = new UUID(0, 2);
    private static final UUID BUYER_ID = new UUID(0, 3);
    private static final UUID LOCATION_ID = new UUID(0, 4);
    private static final EventMentionNormalizationDescriptor DESCRIPTOR =
            new EventMentionNormalizationDescriptor(NormalizedEventMention.VERSION, "entity-resolution-test-v1");

    private final EventMentionNormalizer normalizer =
            new EventMentionNormalizer(new EventDescriptionNormalizer(), new EventTimeNormalizer());

    @Test
    void producesTheSameVersionedSnapshotForLexicallyEquivalentInput() {
        var first = normalize(" ACME—acquired   Beta! ", "ACME", "New—York");
        var repeated = normalize("acme acquired beta", "acme", "new york");

        assertThat(first.description()).isEqualTo("acme acquired beta");
        assertThat(first.normalizationHash()).isEqualTo(repeated.normalizationHash());
        assertThat(first.participants())
                .extracting(NormalizedEventArgument::normalizedName)
                .containsExactly("acme");
        assertThat(first.locations())
                .extracting(NormalizedEventArgument::normalizedName)
                .containsExactly("new york");
        assertThat(first.descriptor()).isEqualTo(DESCRIPTOR);
    }

    @Test
    void storesRelativeTimeAnchoredOnPublication() {
        var timeEvidence = new EvidenceReference(new UUID(0, 5), "a".repeat(64), 0, "last week".length(), "last week");
        var time = new MentionedTime(
                "last week", EventTimeKind.APPROXIMATE, TimeGranularity.UNKNOWN, null, null, timeEvidence);
        var publication = new PublicationContext(Instant.parse("2026-11-05T14:00:00Z"), "en");

        var withPublication = normalize("acme acquired beta", "acme", "new york", time, timeEvidence, publication);
        var withoutPublication = normalize("acme acquired beta", "acme", "new york", time, timeEvidence, null);

        assertThat(withPublication.time().normalizationVersion()).isEqualTo(EventTimeNormalizer.VERSION);
        assertThat(withPublication.time().interval())
                .contains(new CanonicalTimeInterval(
                        Instant.parse("2026-10-25T00:00:00Z"), Instant.parse("2026-11-03T00:00:00Z")));
        assertThat(withoutPublication.time().bounded()).isFalse();
        assertThat(withPublication.normalizationHash()).isNotEqualTo(withoutPublication.normalizationHash());
    }

    private NormalizedEventMention normalize(String statement, String buyer, String location) {
        return normalize(statement, buyer, location, MentionedTime.unknown(), null, null);
    }

    private NormalizedEventMention normalize(
            String statement,
            String buyer,
            String location,
            MentionedTime time,
            EvidenceReference timeEvidence,
            PublicationContext publication) {
        var articleId = new UUID(0, 5);
        var contentHash = "a".repeat(64);
        var evidenceText = buyer + " in " + location;
        var evidence = new EvidenceReference(articleId, contentHash, 0, evidenceText.length(), evidenceText);
        var mention = new EventMention(
                articleId,
                contentHash,
                EventType.ACQUISITION,
                statement,
                EventModality.OCCURRED,
                null,
                List.of(
                        new EventArgument(EventArgumentRole.BUYER, buyer, evidence),
                        new EventArgument(EventArgumentRole.LOCATION, location, evidence)),
                time,
                timeEvidence == null ? List.of(evidence) : List.of(evidence, timeEvidence));
        var resolutions = new MentionEntityResolutionBatch(
                UUID.randomUUID(),
                MENTION_ID,
                DESCRIPTOR.entityResolutionVersion(),
                List.of(
                        resolution(0, EventArgumentRole.BUYER, buyer, "acme", BUYER_ID),
                        resolution(1, EventArgumentRole.LOCATION, location, "new york", LOCATION_ID)));
        return normalizer.normalize(
                new PersistedEventMention(MENTION_ID, RUN_ID, mention, publication), resolutions, DESCRIPTOR);
    }

    private static MentionEntityResolution resolution(
            int index, EventArgumentRole role, String source, String normalized, UUID entityId) {
        return new MentionEntityResolution(
                index,
                role,
                source,
                normalized,
                EntityResolutionStatus.RESOLVED,
                Optional.of(entityId),
                1.0,
                List.of(),
                List.of());
    }
}
