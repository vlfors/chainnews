package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class CandidateRetrievalPolicyTest {

    @Test
    void acceptsAValidVersionedPolicy() {
        var policy = new CandidateRetrievalPolicy(CandidateRetrievalPolicy.VERSION, 10, 100, 0.70);

        assertThat(policy.eventLimit()).isEqualTo(10);
        assertThat(policy.mentionPoolLimit()).isEqualTo(100);
        assertThat(policy.minimumSimilarity()).isEqualTo(0.70);
    }

    @Test
    void rejectsInvalidLimitsAndThresholds() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CandidateRetrievalPolicy(CandidateRetrievalPolicy.VERSION, 0, 100, 0.70))
                .withMessage("eventLimit must be positive");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CandidateRetrievalPolicy(CandidateRetrievalPolicy.VERSION, 10, 9, 0.70))
                .withMessage("mentionPoolLimit must be greater than or equal to eventLimit");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CandidateRetrievalPolicy(CandidateRetrievalPolicy.VERSION, 10, 100, Double.NaN))
                .withMessage("minimumSimilarity must be finite and between -1 and 1");
    }
}
