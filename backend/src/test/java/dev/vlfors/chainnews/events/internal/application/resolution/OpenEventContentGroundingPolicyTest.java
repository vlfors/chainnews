package dev.vlfors.chainnews.events.internal.application.resolution;

import dev.vlfors.chainnews.events.internal.application.extraction.EventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTrigger;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReference;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class OpenEventContentGroundingPolicyTest {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "CRUDE_PRODUCTION_CUT",
                "MARKET_STATEMENT",
                "EXPECTED_SUPPLY_TIGHTENING",
                "INVESTOR_EXIT_FROM_RISK_ASSETS",
                "SALES_REDUCTION",
                "EXPORT_RULES_INTRODUCTION"
            })
    void groundsObservedOpenEventsFromALiteralTriggerInSourceEvidence(String rawTypeLabel) {
        assertThat(openMention(rawTypeLabel, true)).matches(OpenEventContentGroundingPolicy::grounded);
    }

    @Test
    void doesNotGroundATriggerlessMention() {
        assertThat(OpenEventContentGroundingPolicy.grounded(openMention("CRUDE_PRODUCTION_CUT", false)))
                .isFalse();
    }

    @Test
    void doesNotChangeTheTypedResolutionRoute() {
        var open = openMention("PRODUCTION_CHANGE", true);
        var typed = new EventMention(
                open.articleId(),
                open.contentHash(),
                EventType.PRODUCTION_CHANGE,
                open.statement(),
                open.modality(),
                open.trigger(),
                open.arguments(),
                open.time(),
                open.evidence());

        assertThat(OpenEventContentGroundingPolicy.grounded(typed)).isFalse();
    }

    private static EventMention openMention(String rawTypeLabel, boolean withTrigger) {
        var articleId = UUID.randomUUID();
        var text = "Saudi Arabia will cut crude production.";
        var evidence = new EvidenceReference(articleId, "a".repeat(64), 0, text.length(), text);
        return new EventMention(
                articleId,
                evidence.contentHash(),
                null,
                text,
                EventModality.PLANNED,
                withTrigger ? new EventTrigger("cut", evidence) : null,
                List.of(),
                MentionedTime.unknown(),
                List.of(evidence),
                rawTypeLabel);
    }
}
