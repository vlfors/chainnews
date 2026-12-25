package dev.vlfors.chainnews.events.internal.adapter.retrieval;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CandidateRetrievalPropertiesTest {

    @Test
    void suppliesMvpDefaults() {
        var properties = new CandidateRetrievalProperties(null, null, null);

        assertThat(properties.eventLimit()).isEqualTo(10);
        assertThat(properties.mentionPoolLimit()).isEqualTo(100);
        assertThat(properties.minimumSimilarity()).isEqualTo(0.70);
    }
}
