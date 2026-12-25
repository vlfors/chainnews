package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class CandidateEventTest {

    @Test
    void requiresAggregatesToMatchSupportingEvidence() {
        var supporting = List.of(new SupportingMention(UUID.randomUUID(), 0.91, 2, UUID.randomUUID(), 1));

        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CandidateEvent(UUID.randomUUID(), supporting, 0.90, 2, 3))
                .withMessage("maxSimilarity must match supportingMentions");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CandidateEvent(UUID.randomUUID(), supporting, 0.91, 1, 3))
                .withMessage("minRank must match supportingMentions");
    }
}
