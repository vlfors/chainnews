package dev.vlfors.chainnews.events.internal.application.classification;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReferenceDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTimeDraft;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EventMentionDraftClassifierTest {

    private final EventMentionDraftClassifier classifier = new EventMentionDraftClassifier();

    @Test
    void mapsExactCanonicalLabelsWithoutChangingRawLabels() {
        var draft = draft("FUNDING", "RECIPIENT");

        var classified = classifier.classify(draft);

        assertThat(classified.type()).isEqualTo(EventType.FUNDING);
        assertThat(classified.rawTypeLabel()).isEqualTo("FUNDING");
        assertThat(classified.arguments()).singleElement().satisfies(argument -> {
            assertThat(argument.role()).isEqualTo(EventArgumentRole.RECIPIENT);
            assertThat(argument.rawRoleLabel()).isEqualTo("RECIPIENT");
        });
    }

    @Test
    void normalizesLabelFormattingWithoutChangingRawLabels() {
        var classified = classifier.classify(draft("public-statement", "rated entity"));

        assertThat(classified.type()).isEqualTo(EventType.PUBLIC_STATEMENT);
        assertThat(classified.rawTypeLabel()).isEqualTo("public-statement");
        assertThat(classified.arguments()).singleElement().satisfies(argument -> {
            assertThat(argument.role()).isEqualTo(EventArgumentRole.RATED_ENTITY);
            assertThat(argument.rawRoleLabel()).isEqualTo("rated entity");
        });
    }

    @Test
    void preservesSemanticClassificationForPreviouslyUnseenLabels() {
        var draft = new EventMentionDraft(
                EventType.MARKET_MOVEMENT,
                "A previously unseen crude benchmark surged",
                EventModality.OCCURRED,
                null,
                List.of(new EventArgumentDraft(
                        EventArgumentRole.ASSET, "the benchmark", "P001", "UNFAMILIAR_BENCHMARK")),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")),
                "UNFAMILIAR_CRUDE_BENCHMARK_SURGE");

        var classified = classifier.classify(draft);

        assertThat(classified.type()).isEqualTo(EventType.MARKET_MOVEMENT);
        assertThat(classified.rawTypeLabel()).isEqualTo("UNFAMILIAR_CRUDE_BENCHMARK_SURGE");
        assertThat(classified.arguments()).singleElement().satisfies(argument -> {
            assertThat(argument.role()).isEqualTo(EventArgumentRole.ASSET);
            assertThat(argument.rawRoleLabel()).isEqualTo("UNFAMILIAR_BENCHMARK");
        });
    }

    @Test
    void doesNotGuessATypeFromANovelRawLabelAlone() {
        var classified = classifier.classify(draft("CRUDE_PRICE_INCREASE", "COMMODITY"));

        assertThat(classified.type()).isNull();
        assertThat(classified.arguments().getFirst().role()).isNull();
    }

    @Test
    void leavesUnknownLabelsForALaterClassifier() {
        var classified = classifier.classify(draft("PROTOCOL_GOVERNANCE_VOTE", "BENEFICIARY"));

        assertThat(classified.type()).isNull();
        assertThat(classified.arguments().getFirst().role()).isNull();
        assertThat(classified.rawTypeLabel()).isEqualTo("PROTOCOL_GOVERNANCE_VOTE");
        assertThat(classified.arguments().getFirst().rawRoleLabel()).isEqualTo("BENEFICIARY");
    }

    private static EventMentionDraft draft(String type, String role) {
        return new EventMentionDraft(
                null,
                "Acme received funding",
                EventModality.OCCURRED,
                null,
                List.of(new EventArgumentDraft(null, "Acme", "P001", role)),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")),
                type);
    }
}
