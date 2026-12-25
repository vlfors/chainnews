package dev.vlfors.chainnews.events.internal.application.classification;

import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class EventMentionClassificationTest {

    private static final UUID MENTION_ID = UUID.fromString("10000000-0000-0000-0000-000000000119");

    @Test
    void representsMappedUnmappedAndDisputedDecisionsSeparately() {
        var mapped = new EventMentionClassification(MENTION_ID, EventType.FUNDING, "EXACT_LABEL", "classification-v1");
        var unmapped = EventMentionClassification.unmapped(MENTION_ID, "NO_CANONICAL_MATCH", "classification-v1");
        var disputed = EventMentionClassification.disputed(MENTION_ID, "CONFLICTING_SIGNALS", "classification-v1");

        assertThat(mapped.state()).isEqualTo(EventMentionClassification.State.MAPPED);
        assertThat(mapped.mappedType()).isEqualTo(EventType.FUNDING);
        assertThat(unmapped.state()).isEqualTo(EventMentionClassification.State.UNMAPPED);
        assertThat(unmapped.mappedType()).isNull();
        assertThat(disputed.state()).isEqualTo(EventMentionClassification.State.DISPUTED);
        assertThat(disputed.mappedType()).isNull();
    }

    @Test
    void rejectsATypeOnANonMappedDecision() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new EventMentionClassification(
                        MENTION_ID,
                        EventType.FUNDING,
                        EventMentionClassification.State.UNMAPPED,
                        "INVALID",
                        "classification-v1"));
    }
}
