package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbeddingIdentity;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class RetrieveCandidateMentionsTest {

    private static final UUID SOURCE_ID = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID FIRST_ID = UUID.fromString("20000000-0000-0000-0000-000000000001");
    private static final UUID SECOND_ID = UUID.fromString("30000000-0000-0000-0000-000000000001");

    private final CandidateRetrievalPolicy policy =
            new CandidateRetrievalPolicy(CandidateRetrievalPolicy.VERSION, 2, 5, 0.70);

    @Test
    void returnsAuditableDeterministicallyRankedHits() {
        var expected = List.of(
                new RetrievedMentionCandidate(FIRST_ID, 0.90, 1), new RetrievedMentionCandidate(SECOND_ID, 0.80, 2));
        var useCase = new RetrieveCandidateMentions(policy, request -> expected);

        var result = useCase.execute(identity(), EventType.ACQUISITION);

        assertThat(result.sourceIdentity()).isEqualTo(identity());
        assertThat(result.sourceEventType()).isEqualTo(EventType.ACQUISITION);
        assertThat(result.policy()).isEqualTo(policy);
        assertThat(result.hits()).containsExactlyElementsOf(expected);
    }

    @Test
    void rejectsSourceDuplicatesAndUnstableOrderingFromAnAdapter() {
        var containsSource = new RetrieveCandidateMentions(
                policy, request -> List.of(new RetrievedMentionCandidate(SOURCE_ID, 0.90, 1)));
        var wrongOrder = new RetrieveCandidateMentions(
                policy,
                request -> List.of(
                        new RetrievedMentionCandidate(FIRST_ID, 0.80, 1),
                        new RetrievedMentionCandidate(SECOND_ID, 0.90, 2)));

        assertThatIllegalStateException()
                .isThrownBy(() -> containsSource.execute(identity(), EventType.ACQUISITION))
                .withMessage("retriever must exclude the source mention");
        assertThatIllegalStateException()
                .isThrownBy(() -> wrongOrder.execute(identity(), EventType.ACQUISITION))
                .withMessage("retriever results are not deterministically ordered");
    }

    private static EventMentionEmbeddingIdentity identity() {
        return new EventMentionEmbeddingIdentity(
                SOURCE_ID, 1, "representation-v1", "a".repeat(64), "test", "model", "model-v1");
    }
}
