package dev.vlfors.chainnews.events.internal.application.embedding;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgument;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTimeKind;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTrigger;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReference;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTime;
import dev.vlfors.chainnews.events.internal.application.extraction.TimeGranularity;
import dev.vlfors.chainnews.events.internal.application.entity.EntityResolutionStatus;
import dev.vlfors.chainnews.events.internal.application.entity.MentionEntityResolution;
import dev.vlfors.chainnews.events.internal.application.entity.MentionEntityResolutionBatch;
import dev.vlfors.chainnews.events.internal.application.normalization.EventDescriptionNormalizer;
import dev.vlfors.chainnews.events.internal.application.normalization.EventMentionNormalizationDescriptor;
import dev.vlfors.chainnews.events.internal.application.normalization.EventMentionNormalizer;
import dev.vlfors.chainnews.events.internal.application.normalization.NormalizedEventMention;
import dev.vlfors.chainnews.events.internal.application.resolution.time.EventTimeNormalizer;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

final class EventMentionEmbeddingTestFixtures {

    static final UUID ARTICLE_ID = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final UUID RUN_ID = UUID.fromString("20000000-0000-0000-0000-000000000002");
    static final UUID MENTION_ID = UUID.fromString("30000000-0000-0000-0000-000000000003");
    static final UUID BUYER_ENTITY_ID = UUID.fromString("40000000-0000-0000-0000-000000000004");
    static final UUID TARGET_ENTITY_ID = UUID.fromString("50000000-0000-0000-0000-000000000005");
    static final EventMentionNormalizationDescriptor NORMALIZATION_DESCRIPTOR =
            new EventMentionNormalizationDescriptor(NormalizedEventMention.VERSION, "entity-resolution-test-v1");
    static final String CONTENT_HASH = "a".repeat(64);
    private static final String EVIDENCE_TEXT = "Acme acquired Beta on 2026-10-20.";

    private EventMentionEmbeddingTestFixtures() {}

    static PersistedEventMention persistedMention() {
        return new PersistedEventMention(MENTION_ID, RUN_ID, mention());
    }

    static NormalizedEventMention normalizedMention() {
        var resolutions = new MentionEntityResolutionBatch(
                UUID.randomUUID(),
                MENTION_ID,
                NORMALIZATION_DESCRIPTOR.entityResolutionVersion(),
                List.of(
                        resolution(0, EventArgumentRole.TARGET, "Beta", "beta", TARGET_ENTITY_ID),
                        resolution(1, EventArgumentRole.BUYER, "Acme", "acme", BUYER_ENTITY_ID)));
        return new EventMentionNormalizer(new EventDescriptionNormalizer(), new EventTimeNormalizer())
                .normalize(persistedMention(), resolutions, NORMALIZATION_DESCRIPTOR);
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

    static EventMention mention() {
        var evidence = evidence();
        return new EventMention(
                ARTICLE_ID,
                CONTENT_HASH,
                EventType.ACQUISITION,
                "Acme acquired Beta.",
                EventModality.OCCURRED,
                new EventTrigger("acquired", evidence),
                List.of(
                        new EventArgument(EventArgumentRole.TARGET, "Beta", evidence),
                        new EventArgument(EventArgumentRole.BUYER, "Acme", evidence)),
                new MentionedTime("2026-10-20", EventTimeKind.EXACT, TimeGranularity.DAY, "2026-10-20", null, evidence),
                List.of(evidence));
    }

    static EvidenceReference evidence() {
        return new EvidenceReference(ARTICLE_ID, CONTENT_HASH, 0, EVIDENCE_TEXT.length(), EVIDENCE_TEXT);
    }
}
