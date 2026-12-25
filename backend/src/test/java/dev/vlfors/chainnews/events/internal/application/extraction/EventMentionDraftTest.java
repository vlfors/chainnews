package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.vlfors.chainnews.events.internal.application.extraction.EventMentionTestFixtures.validMention;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

class EventMentionDraftTest {

    @Test
    void retainsTheSourceModality() {
        var draft = validMention(EventModality.OCCURRED);

        assertThat(draft.modality()).isEqualTo(EventModality.OCCURRED);
    }

    @Test
    void rejectsMissingModality() {
        assertThatNullPointerException()
                .isThrownBy(() -> new EventMentionDraft(
                        EventType.ACQUISITION,
                        "Acme acquired Beta",
                        null,
                        null,
                        List.of(),
                        MentionedTimeDraft.unknown(),
                        List.of(new EvidenceReferenceDraft("P001"))))
                .withMessage("modality must not be null");
    }

    @Test
    void rejectsMissingExplicitTime() {
        assertThatNullPointerException()
                .isThrownBy(() -> new EventMentionDraft(
                        EventType.ACQUISITION,
                        "Acme acquired Beta",
                        EventModality.OCCURRED,
                        null,
                        List.of(),
                        null,
                        List.of(new EvidenceReferenceDraft("P001"))))
                .withMessage("time must not be null");
    }
}
