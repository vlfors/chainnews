package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EpisodeContextGroundingTest {
    private static final String FIRST = "The regulator granted approval to Alpha on March 5.";
    private static final String SECOND = "The regulator granted approval to Beta on March 9.";
    private static final String REFERENCE = "After approval was granted, the authority issued instructions.";
    private static final List<ArticleSegment> SEGMENTS =
            List.of(segment("P001", 0, FIRST), segment("P002", 100, SECOND), segment("P003", 200, REFERENCE));
    private final EpisodeContextGrounding grounding = new EpisodeContextGrounding();

    @Test
    void borrowsOnlyGroundedMissingFactsFromAnEarlierUniqueOccurrence() {
        var anchor = anchor("Alpha", "P001", "March 5", "2026-03-05");
        var reference = reference(List.of(), MentionedTimeDraft.unknown());
        var proposal = new EpisodeReferenceDraft(1, 0, "approval was granted", FIRST);

        var grounded = grounding
                .apply(List.of(anchor, reference), List.of(proposal), SEGMENTS)
                .getLast();

        assertThat(grounded.statement()).isEqualTo(reference.statement());
        assertThat(grounded.trigger()).isEqualTo(reference.trigger());
        assertThat(grounded.arguments()).isEqualTo(anchor.arguments());
        assertThat(grounded.time()).isEqualTo(anchor.time());
    }

    @Test
    void doesNotSelectOneOfTwoPlausibleApprovalsEvenIfOneWasProposed() {
        var alpha = anchor("Alpha", "P001", "March 5", "2026-03-05");
        var beta = anchor("Beta", "P002", "March 9", "2026-03-09");
        var reference = reference(List.of(), MentionedTimeDraft.unknown());
        var proposal = new EpisodeReferenceDraft(2, 0, "approval was granted", FIRST);

        assertThat(grounding
                        .apply(List.of(alpha, beta, reference), List.of(proposal), SEGMENTS)
                        .getLast())
                .isEqualTo(reference);
    }

    @Test
    void doesNotBorrowWhenTheRoleOrDateConflicts() {
        var alpha = anchor("Alpha", "P001", "March 5", "2026-03-05");
        var differentParty = reference(
                List.of(new EventArgumentDraft(EventArgumentRole.SUBJECT, "Beta", "P002")),
                MentionedTimeDraft.unknown());
        var differentDay = reference(List.of(), time("March 9", "2026-03-09", "P002"));
        var proposal = new EpisodeReferenceDraft(1, 0, "approval was granted", FIRST);

        assertThat(grounding
                        .apply(List.of(alpha, differentParty), List.of(proposal), SEGMENTS)
                        .getLast())
                .isEqualTo(differentParty);
        assertThat(grounding
                        .apply(List.of(alpha, differentDay), List.of(proposal), SEGMENTS)
                        .getLast())
                .isEqualTo(differentDay);
    }

    @Test
    void requiresVerbatimQuotesContainingTheInheritedFacts() {
        var alpha = anchor("Alpha", "P001", "March 5", "2026-03-05");
        var reference = reference(List.of(), MentionedTimeDraft.unknown());

        for (var quote : List.of("The regulator granted approval", SECOND)) {
            var proposal = new EpisodeReferenceDraft(1, 0, "approval was granted", quote);
            assertThat(grounding
                            .apply(List.of(alpha, reference), List.of(proposal), SEGMENTS)
                            .getLast())
                    .isEqualTo(reference);
        }
    }

    @Test
    void doesNotPropagateFromAnUnresolvedReferenceOrFollowCycles() {
        var alpha = anchor("Alpha", "P001", "March 5", "2026-03-05");
        var reference = reference(List.of(), MentionedTimeDraft.unknown());
        var proposals = List.of(
                new EpisodeReferenceDraft(0, 1, "granted approval", REFERENCE),
                new EpisodeReferenceDraft(1, 0, "approval was granted", FIRST));

        assertThat(grounding.apply(List.of(alpha, reference), proposals, SEGMENTS))
                .containsExactly(alpha, reference);
    }

    private static EventMentionDraft anchor(String party, String segment, String expression, String date) {
        return new EventMentionDraft(
                EventType.REGULATORY_DECISION,
                "The regulator granted approval to " + party,
                EventModality.OCCURRED,
                new TriggerDraft("granted approval", segment),
                List.of(new EventArgumentDraft(EventArgumentRole.SUBJECT, party, segment)),
                time(expression, date, segment),
                List.of(new EvidenceReferenceDraft(segment)),
                "APPROVAL_GRANTED");
    }

    private static EventMentionDraft reference(List<EventArgumentDraft> arguments, MentionedTimeDraft time) {
        return new EventMentionDraft(
                EventType.REGULATORY_DECISION,
                "approval was granted",
                EventModality.OCCURRED,
                new TriggerDraft("approval was granted", "P003"),
                arguments,
                time,
                List.of(
                        new EvidenceReferenceDraft("P001"),
                        new EvidenceReferenceDraft("P002"),
                        new EvidenceReferenceDraft("P003")),
                "APPROVAL_GRANTED");
    }

    private static MentionedTimeDraft time(String expression, String date, String segment) {
        return new MentionedTimeDraft(expression, EventTimeKind.EXACT, TimeGranularity.DAY, date, null, segment);
    }

    private static ArticleSegment segment(String id, int offset, String text) {
        return new ArticleSegment(id, offset, offset + text.length(), text);
    }
}
