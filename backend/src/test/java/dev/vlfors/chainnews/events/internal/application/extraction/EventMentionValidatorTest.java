package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static dev.vlfors.chainnews.events.internal.application.extraction.EventMentionTestFixtures.evidenceSegment;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventMentionTestFixtures.validMention;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventMentionValidatorTest {

    private final EventMentionValidator validator = new EventMentionValidator();

    @ParameterizedTest
    @EnumSource(EventModality.class)
    void acceptsEverySupportedModality(EventModality modality) {
        var draft = validMention(modality);

        assertThat(validator.validate(draft)).isSameAs(draft);
    }

    @Test
    void acceptsSourceBoundFieldsThatOccurInEvidence() {
        var draft = new EventMentionDraft(
                EventType.ACQUISITION,
                "Acme acquired Beta on Monday",
                EventModality.OCCURRED,
                new TriggerDraft("acquired", "P001"),
                List.of(
                        new EventArgumentDraft(EventArgumentRole.BUYER, "Acme", "P001"),
                        new EventArgumentDraft(EventArgumentRole.TARGET, "Beta", "P001")),
                new MentionedTimeDraft("Monday", EventTimeKind.EXACT, TimeGranularity.DAY, "2026-10-12", null, "P001"),
                List.of(new EvidenceReferenceDraft("P001")));
        var segment = new ArticleSegment("P001", 0, 28, "Acme acquired Beta on Monday");

        assertThat(validator.validate(draft, List.of(segment))).isSameAs(draft);
    }

    @Test
    void rejectsMissingDraft() {
        assertThatNullPointerException()
                .isThrownBy(() -> validator.validate(null))
                .withMessage("draft must not be null");
    }

    @Test
    void acceptsAnUnmappedCanonicalTypeWhenTheRawLabelIsRetained() {
        var draft = new EventMentionDraft(
                null,
                "Acme acquired Beta",
                EventModality.OCCURRED,
                null,
                List.of(),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")),
                "PROTOCOL_GOVERNANCE_VOTE");

        assertThat(validator.validate(draft)).isSameAs(draft);
        assertThat(draft.type()).isNull();
        assertThat(draft.rawTypeLabel()).isEqualTo("PROTOCOL_GOVERNANCE_VOTE");
    }

    @Test
    void acceptsAnUnknownRawRoleWithoutApplyingTypeSpecificRoleChecks() {
        var draft = new EventMentionDraft(
                EventType.FUNDING,
                "Acme received a grant",
                EventModality.OCCURRED,
                null,
                List.of(new EventArgumentDraft(null, "Acme", "P001", "BENEFICIARY")),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")));

        assertThat(validator.validate(draft)).isSameAs(draft);
        assertThat(draft.arguments().getFirst().rawRoleLabel()).isEqualTo("BENEFICIARY");
    }

    @Test
    void rejectsBlankStatement() {
        var draft = mention(EventType.ACQUISITION, " ");

        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(draft))
                .withMessage("statement must not be blank");
    }

    @Test
    void rejectsMentionWithoutEvidence() {
        var draft = new EventMentionDraft(
                EventType.ACQUISITION,
                "Acme acquired Beta",
                EventModality.OCCURRED,
                null,
                List.of(),
                MentionedTimeDraft.unknown(),
                List.of());

        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(draft))
                .withMessage("evidence must not be empty");
    }

    @Test
    void rejectsUnknownEvidenceSegment() {
        var draft = validMention(EventModality.OCCURRED);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(draft, List.of(new ArticleSegment("P002", 0, 5, "Other"))))
                .withMessage("unknown evidence segmentId: P001");
    }

    @Test
    void rejectsTriggerThatDoesNotOccurVerbatimInItsSegment() {
        var draft = new EventMentionDraft(
                EventType.ACQUISITION,
                "Acme acquired Beta",
                EventModality.OCCURRED,
                new TriggerDraft("bought", "P001"),
                List.of(),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")));

        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(draft, List.of(evidenceSegment())))
                .withMessage("trigger must occur verbatim in segment P001");
    }

    @Test
    void retainsRoleMappingEvenWhenItDoesNotMatchTheRawTypeLabel() {
        var draft = new EventMentionDraft(
                EventType.ACQUISITION,
                "Acme acquired Beta in London",
                EventModality.OCCURRED,
                null,
                List.of(new EventArgumentDraft(EventArgumentRole.LOCATION, "London", "P001")),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")));

        assertThat(validator.validate(draft)).isSameAs(draft);
    }

    @Test
    void rejectsKnownTimeWithoutNormalizedStart() {
        var draft = new EventMentionDraft(
                EventType.ACQUISITION,
                "Acme acquired Beta on Monday",
                EventModality.OCCURRED,
                null,
                List.of(),
                new MentionedTimeDraft("Monday", EventTimeKind.EXACT, TimeGranularity.DAY, null, null, "P001"),
                List.of(new EvidenceReferenceDraft("P001")));

        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(draft))
                .withMessage("time start must not be null");
    }

    @Test
    void rejectsFieldsOnUnknownTime() {
        var draft = new EventMentionDraft(
                EventType.ACQUISITION,
                "Acme acquired Beta",
                EventModality.OCCURRED,
                null,
                List.of(),
                new MentionedTimeDraft("yesterday", EventTimeKind.UNKNOWN, TimeGranularity.UNKNOWN, null, null, null),
                List.of(new EvidenceReferenceDraft("P001")));

        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(draft))
                .withMessage("time expression must be null for UNKNOWN time");
    }

    @Test
    void rejectsUnsupportedModalityDuringDeserialization() {
        var json = """
                {
                  "type": "ACQUISITION",
                  "statement": "Acme acquired Beta",
                  "modality": "UNKNOWN",
                  "arguments": [],
                  "time": {
                    "expression": null,
                    "start": null,
                    "end": null,
                    "kind": "UNKNOWN",
                    "granularity": "UNKNOWN",
                    "segmentId": null
                  },
                  "evidence": [{"segmentId": "P001"}]
                }
                """;

        assertThatThrownBy(() -> new ObjectMapper().readValue(json, EventMentionDraft.class))
                .isInstanceOf(JacksonException.class);
    }

    @Test
    void rejectsUnsupportedEventTypeDuringDeserialization() {
        var json = responseJson("UNSUPPORTED_EVENT", "BUYER");

        assertThatThrownBy(() -> new ObjectMapper().readValue(json, EventMentionDraft.class))
                .isInstanceOf(JacksonException.class);
    }

    @Test
    void rejectsUnsupportedArgumentRoleDuringDeserialization() {
        var json = responseJson("ACQUISITION", "UNSUPPORTED_ROLE");

        assertThatThrownBy(() -> new ObjectMapper().readValue(json, EventMentionDraft.class))
                .isInstanceOf(JacksonException.class);
    }

    private static EventMentionDraft mention(EventType type, String statement) {
        return new EventMentionDraft(
                type,
                statement,
                EventModality.OCCURRED,
                null,
                List.of(),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")));
    }

    private static String responseJson(String type, String role) {
        return """
                {
                  "type": "%s",
                  "statement": "Acme acquired Beta",
                  "modality": "OCCURRED",
                  "arguments": [
                    {"role": "%s", "value": "Acme", "segmentId": "P001"}
                  ],
                  "time": {
                    "expression": null,
                    "start": null,
                    "end": null,
                    "kind": "UNKNOWN",
                    "granularity": "UNKNOWN",
                    "segmentId": null
                  },
                  "evidence": [{"segmentId": "P001"}]
                }
                """.formatted(type, role);
    }
}
