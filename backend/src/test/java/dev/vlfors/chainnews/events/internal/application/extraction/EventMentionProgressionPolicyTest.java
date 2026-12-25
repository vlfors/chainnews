package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventMentionTestFixtures.verifiedMention;

class EventMentionProgressionPolicyTest {

    private final EventMentionProgressionPolicy policy = new EventMentionProgressionPolicy();

    @ParameterizedTest
    @EnumSource(
            value = EventModality.class,
            names = {"OCCURRED", "ONGOING"})
    void resolvesEventsPresentedAsActual(EventModality modality) {
        var decision = policy.evaluate(mention(modality));

        assertThat(decision.disposition()).isEqualTo(MentionDisposition.RESOLVE);
        assertThat(decision.reason()).isEqualTo("Source presents the event as actual");
        assertThat(decision.policyVersion()).isEqualTo(EventMentionProgressionPolicy.VERSION);
    }

    @Test
    void resolvesPlannedEvents() {
        var decision = policy.evaluate(mention(EventModality.PLANNED));

        assertThat(decision.disposition()).isEqualTo(MentionDisposition.RESOLVE);
        assertThat(decision.reason()).isEqualTo("Source presents the event as planned");
        assertThat(decision.policyVersion()).isEqualTo("event-mention-progression-v2");
    }

    @ParameterizedTest
    @EnumSource(
            value = EventModality.class,
            names = {"POSSIBLE", "DENIED"})
    void retainsNonActualEventsWithoutResolvingThem(EventModality modality) {
        var decision = policy.evaluate(mention(modality));

        assertThat(decision.disposition()).isEqualTo(MentionDisposition.RETAIN_ONLY);
        assertThat(decision.reason()).isNotBlank();
        assertThat(decision.policyVersion()).isEqualTo(EventMentionProgressionPolicy.VERSION);
    }

    @Test
    void rejectsMissingMention() {
        assertThatNullPointerException()
                .isThrownBy(() -> policy.evaluate(null))
                .withMessage("mention must not be null");
    }

    private static EventMention mention(EventModality modality) {
        return verifiedMention(modality);
    }
}
