package dev.vlfors.chainnews.events.internal.application.embedding;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class EventMentionEmbeddingTest {

    @Test
    void defensivelyCopiesAValidFiniteVector() {
        var mutable = new ArrayList<>(List.of(0.25F, -0.5F));
        var embedding = embedding(mutable);

        mutable.set(0, 1.0F);

        assertThat(embedding.vector()).containsExactly(0.25F, -0.5F);
        assertThat(embedding.dimensions()).isEqualTo(2);
    }

    @Test
    void rejectsEmptyAndNonFiniteVectors() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> embedding(List.of()))
                .withMessage("vector must not be empty");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> embedding(List.of(Float.NaN)))
                .withMessage("vector must contain only finite values");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> embedding(List.of(Float.POSITIVE_INFINITY)))
                .withMessage("vector must contain only finite values");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> embedding(List.of(0.0F, -0.0F)))
                .withMessage("vector norm must be positive");
    }

    private static EventMentionEmbedding embedding(List<Float> vector) {
        return new EventMentionEmbedding(
                UUID.randomUUID(),
                new EventMentionEmbeddingIdentity(
                        EventMentionEmbeddingTestFixtures.MENTION_ID,
                        1,
                        "representation-v1",
                        "b".repeat(64),
                        "test",
                        "embedding-model",
                        "embedding-model-v1"),
                "type: TEST",
                vector);
    }
}
