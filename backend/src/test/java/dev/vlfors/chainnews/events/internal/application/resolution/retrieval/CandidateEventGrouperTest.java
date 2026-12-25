package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class CandidateEventGrouperTest {

    private static final UUID MENTION_ONE = id("10000000");
    private static final UUID MENTION_TWO = id("20000000");
    private static final UUID MENTION_THREE = id("30000000");
    private static final UUID UNASSIGNED = id("40000000");
    private static final UUID EVENT_A = id("a0000000");
    private static final UUID EVENT_B = id("b0000000");

    private final CandidateEventGrouper grouper = new CandidateEventGrouper();

    @Test
    void groupsAllSupportingMentionsAndKeepsUnassignedEvidence() {
        var hits = List.of(
                hit(MENTION_ONE, 0.95, 1),
                hit(MENTION_TWO, 0.90, 2),
                hit(MENTION_THREE, 0.85, 3),
                hit(UNASSIGNED, 0.80, 4));
        var assignments = Map.of(
                MENTION_ONE, assignment(MENTION_ONE, EVENT_A, 7, 11),
                MENTION_TWO, assignment(MENTION_TWO, EVENT_A, 8, 11),
                MENTION_THREE, assignment(MENTION_THREE, EVENT_B, 3, 4));

        var result = grouper.group(hits, assignments, 10);

        assertThat(result.candidateEvents()).hasSize(2);
        assertThat(result.unassignedHits())
                .extracting(RetrievedMentionCandidate::mentionId)
                .containsExactly(UNASSIGNED);
        assertThat(result.candidateEvents().getFirst()).satisfies(candidate -> {
            assertThat(candidate.eventId()).isEqualTo(EVENT_A);
            assertThat(candidate.maxSimilarity()).isEqualTo(0.95);
            assertThat(candidate.minRank()).isEqualTo(1);
            assertThat(candidate.eventMembershipVersion()).isEqualTo(11);
            assertThat(candidate.supportingMentions())
                    .extracting(SupportingMention::mentionId)
                    .containsExactly(MENTION_ONE, MENTION_TWO);
        });
    }

    @Test
    void appliesEventLimitAfterMentionDeduplication() {
        var hits = List.of(hit(MENTION_ONE, 0.95, 1), hit(MENTION_TWO, 0.90, 2), hit(MENTION_THREE, 0.85, 3));
        var assignments = Map.of(
                MENTION_ONE, assignment(MENTION_ONE, EVENT_A, 1, 2),
                MENTION_TWO, assignment(MENTION_TWO, EVENT_A, 2, 2),
                MENTION_THREE, assignment(MENTION_THREE, EVENT_B, 1, 1));

        var result = grouper.group(hits, assignments, 1);

        assertThat(result.candidateEvents()).extracting(CandidateEvent::eventId).containsExactly(EVENT_A);
        assertThat(result.candidateEvents().getFirst().supportingMentions()).hasSize(2);
    }

    @Test
    void rejectsMixedMembershipVersionsForOneEvent() {
        var hits = List.of(hit(MENTION_ONE, 0.95, 1), hit(MENTION_TWO, 0.90, 2));
        var assignments = Map.of(
                MENTION_ONE, assignment(MENTION_ONE, EVENT_A, 1, 5),
                MENTION_TWO, assignment(MENTION_TWO, EVENT_A, 2, 6));

        assertThatExceptionOfType(InconsistentAssignmentSnapshotException.class)
                .isThrownBy(() -> grouper.group(hits, assignments, 10));
    }

    private static RetrievedMentionCandidate hit(UUID mentionId, double similarity, int rank) {
        return new RetrievedMentionCandidate(mentionId, similarity, rank);
    }

    private static ActiveAssignmentSnapshot assignment(
            UUID mentionId, UUID eventId, long assignmentVersion, long membershipVersion) {
        return new ActiveAssignmentSnapshot(
                mentionId,
                UUID.nameUUIDFromBytes((mentionId + "assignment").getBytes(StandardCharsets.UTF_8)),
                assignmentVersion,
                eventId,
                membershipVersion);
    }

    private static UUID id(String prefix) {
        return UUID.fromString(prefix + "-0000-0000-0000-000000000001");
    }
}
