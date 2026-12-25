package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class EventTimeValidatorTest {

    private static final Set<String> EVIDENCE = Set.of("P001");

    private final EventTimeValidator validator = new EventTimeValidator();

    @ParameterizedTest
    @MethodSource("validExactValues")
    void acceptsExactTimeInTheFormatRequiredByItsGranularity(TimeGranularity granularity, String normalizedValue) {
        var time = new MentionedTimeDraft(
                "reported time", EventTimeKind.EXACT, granularity, normalizedValue, null, "P001");

        assertThat(validator.validate(time, EVIDENCE)).isSameAs(time);
    }

    @Test
    void acceptsApproximateTimeWithoutAProducedDate() {
        var time = new MentionedTimeDraft(
                "recently", EventTimeKind.APPROXIMATE, TimeGranularity.UNKNOWN, null, null, "P001");

        assertThat(validator.validate(time, EVIDENCE)).isSameAs(time);
    }

    @Test
    void acceptsApproximateTimeWithNormalizedBounds() {
        var time = new MentionedTimeDraft(
                "around the middle of October",
                EventTimeKind.APPROXIMATE,
                TimeGranularity.DAY,
                "2026-10-14",
                "2026-10-16",
                "P001");

        assertThat(validator.validate(time, EVIDENCE)).isSameAs(time);
    }

    @Test
    void acceptsAnOrderedInterval() {
        var time = new MentionedTimeDraft(
                "from 10 to 15 October",
                EventTimeKind.INTERVAL,
                TimeGranularity.DAY,
                "2026-10-10",
                "2026-10-15",
                "P001");

        assertThat(validator.validate(time, EVIDENCE)).isSameAs(time);
    }

    @Test
    void acceptsExplicitUnknownTime() {
        var time = MentionedTimeDraft.unknown();

        assertThat(validator.validate(time, EVIDENCE)).isSameAs(time);
    }

    @ParameterizedTest
    @MethodSource("invalidNormalizedValues")
    void rejectsAValueThatDoesNotMatchItsGranularity(TimeGranularity granularity, String invalidValue) {
        var time =
                new MentionedTimeDraft("reported time", EventTimeKind.EXACT, granularity, invalidValue, null, "P001");

        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(time, EVIDENCE))
                .withMessageContaining("invalid " + granularity + " format");
    }

    @Test
    void rejectsExactTimeWithoutAStart() {
        var time = new MentionedTimeDraft("15 October", EventTimeKind.EXACT, TimeGranularity.DAY, null, null, "P001");

        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(time, EVIDENCE))
                .withMessage("time start must not be null");
    }

    @Test
    void rejectsApproximateTimeWithoutASourceExpression() {
        var time = new MentionedTimeDraft(null, EventTimeKind.APPROXIMATE, TimeGranularity.UNKNOWN, null, null, "P001");

        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(time, EVIDENCE))
                .withMessage("time expression must not be null");
    }

    @Test
    void rejectsIntervalWithoutAnEnd() {
        var time = new MentionedTimeDraft(
                "from 10 October", EventTimeKind.INTERVAL, TimeGranularity.DAY, "2026-10-10", null, "P001");

        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(time, EVIDENCE))
                .withMessage("time end must not be null");
    }

    @Test
    void rejectsMissingGranularityAsInvalidModelData() {
        var time = new MentionedTimeDraft(null, EventTimeKind.UNKNOWN, null, null, null, null);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(time, EVIDENCE))
                .withMessage("time granularity must not be null");
    }

    @Test
    void rejectsAnIntervalWithReversedBounds() {
        var time = new MentionedTimeDraft(
                "from 15 to 10 October",
                EventTimeKind.INTERVAL,
                TimeGranularity.DAY,
                "2026-10-15",
                "2026-10-10",
                "P001");

        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(time, EVIDENCE))
                .withMessage("time start must not be after time end");
    }

    @Test
    void rejectsApproximateEndWithoutAStart() {
        var time = new MentionedTimeDraft(
                "around October", EventTimeKind.APPROXIMATE, TimeGranularity.MONTH, null, "2026-10", "P001");

        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(time, EVIDENCE))
                .withMessage("time start is required when approximate time end is set");
    }

    @Test
    void rejectsAReferencedSegmentThatIsNotEvidence() {
        var time = new MentionedTimeDraft(
                "15 October", EventTimeKind.EXACT, TimeGranularity.DAY, "2026-10-15", null, "P002");

        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(time, EVIDENCE))
                .withMessage("time segmentId must be included in evidence");
    }

    @Test
    void rejectsATimeExpressionMissingFromItsSegment() {
        var time = new MentionedTimeDraft(
                "15 October", EventTimeKind.EXACT, TimeGranularity.DAY, "2026-10-15", null, "P001");
        var segments = Map.of("P001", new ArticleSegment("P001", 0, 19, "The event happened."));

        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validateSourceText(time, segments))
                .withMessage("time expression must occur verbatim in segment P001");
    }

    @Test
    void acceptsATimeExpressionPresentInItsSegment() {
        var text = "The event happened on 15 October.";
        var time = new MentionedTimeDraft(
                "15 October", EventTimeKind.EXACT, TimeGranularity.DAY, "2026-10-15", null, "P001");
        var segments = Map.of("P001", new ArticleSegment("P001", 0, text.length(), text));

        validator.validateSourceText(time, segments);
    }

    @Test
    void rejectsValuesOnUnknownTime() {
        var time = new MentionedTimeDraft(null, EventTimeKind.UNKNOWN, TimeGranularity.DAY, "2026-10-15", null, null);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> validator.validate(time, EVIDENCE))
                .withMessage("time granularity must be UNKNOWN for UNKNOWN time");
    }

    private static Stream<Arguments> validExactValues() {
        return Stream.of(
                Arguments.of(TimeGranularity.INSTANT, "2026-10-15T08:30:00Z"),
                Arguments.of(TimeGranularity.DAY, "2026-10-15"),
                Arguments.of(TimeGranularity.MONTH, "2026-10"),
                Arguments.of(TimeGranularity.YEAR, "2026"));
    }

    private static Stream<Arguments> invalidNormalizedValues() {
        return Stream.of(
                Arguments.of(TimeGranularity.INSTANT, "2026-10-15 08:30"),
                Arguments.of(TimeGranularity.DAY, "15-10-2026"),
                Arguments.of(TimeGranularity.MONTH, "October 2026"),
                Arguments.of(TimeGranularity.YEAR, "year 2026"));
    }
}
