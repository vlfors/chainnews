package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.List;
import java.util.UUID;

final class EventMentionTestFixtures {

    private EventMentionTestFixtures() {}

    static EventMentionDraft validMention(EventModality modality) {
        return new EventMentionDraft(
                EventType.ACQUISITION,
                "Acme acquired Beta",
                modality,
                null,
                List.of(),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")));
    }

    static EventMention verifiedMention(EventModality modality) {
        return verifiedMention(modality, UUID.fromString("10000000-0000-0000-0000-000000000099"), "a".repeat(64));
    }

    static EventMention verifiedMention(EventModality modality, UUID articleId, String contentHash) {
        var evidence = new EvidenceReference(articleId, contentHash, 0, 18, "Acme acquired Beta");
        return new EventMention(
                articleId,
                contentHash,
                EventType.ACQUISITION,
                "Acme acquired Beta",
                modality,
                null,
                List.of(),
                MentionedTime.unknown(),
                List.of(evidence));
    }

    static ArticleSegment evidenceSegment() {
        return new ArticleSegment("P001", 0, 18, "Acme acquired Beta");
    }
}
