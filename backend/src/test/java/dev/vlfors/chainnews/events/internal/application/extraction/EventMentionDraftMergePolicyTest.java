package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EventMentionDraftMergePolicyTest {
    @Test
    void prefersPlannedContentOverOccurredAnnouncementWrapper() {
        var occurred = mention("Saudi Arabia announced a surprise production cut", EventModality.OCCURRED);
        var planned = mention("Saudi Arabia will make a surprise production cut", EventModality.PLANNED);

        assertThat(EventMentionDraftMergePolicy.preferPlannedContent(occurred, planned))
                .contains(planned);
    }

    @Test
    void keepsDifferentEventsAndSameModalityRestatementsSeparate() {
        var cut = mention("Saudi Arabia announced a production cut", EventModality.OCCURRED);
        var increase = mention("Saudi Arabia will increase production", EventModality.PLANNED);
        var otherOccurred = mention("Saudi Arabia reported a production cut", EventModality.OCCURRED);

        assertThat(EventMentionDraftMergePolicy.preferPlannedContent(cut, increase))
                .isEmpty();
        assertThat(EventMentionDraftMergePolicy.preferPlannedContent(cut, otherOccurred))
                .isEmpty();
    }

    private static EventMentionDraft mention(String statement, EventModality modality) {
        return new EventMentionDraft(
                EventType.PRODUCTION_CHANGE,
                statement,
                modality,
                null,
                List.of(),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")));
    }
}
