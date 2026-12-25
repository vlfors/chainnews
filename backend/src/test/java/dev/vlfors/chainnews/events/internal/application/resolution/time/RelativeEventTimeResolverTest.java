package dev.vlfors.chainnews.events.internal.application.resolution.time;

import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class RelativeEventTimeResolverTest {

    /** Thursday; the ISO week starts on Monday 2026-11-02. */
    private static final Instant THURSDAY = Instant.parse("2026-11-05T14:00:00Z");

    private static final PublicationContext ENGLISH = new PublicationContext(THURSDAY, "en");

    private final RelativeEventTimeResolver resolver = new RelativeEventTimeResolver();

    @ParameterizedTest(name = "{0}")
    @MethodSource("dictionary")
    void resolvesEnglishExpressionsAgainstPublicationTime(
            String expression, String expectedStart, String expectedEndExclusive) {
        assertThat(resolver.resolve(expression, EventModality.OCCURRED, ENGLISH))
                .contains(interval(expectedStart, expectedEndExclusive));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Last week", "  last   week ", "last week.", "LAST WEEK,"})
    void ignoresCaseSurroundingWhitespaceAndTrailingPunctuation(String expression) {
        assertThat(resolver.resolve(expression, EventModality.OCCURRED, ENGLISH))
                .contains(interval("2026-10-25T00:00:00Z", "2026-11-03T00:00:00Z"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "recently",
                "earlier",
                "previously",
                "a week after",
                "hours later",
                "the week before",
                "election night",
                "after the US election",
                "in june",
                "last week's rally",
                "within the next one to two weeks",
                "by Monday night",
                "next Monday",
                "before Monday evening"
            })
    void leavesExpressionsOutsideTheDictionaryUnresolved(String expression) {
        assertThat(resolver.resolve(expression, EventModality.OCCURRED, ENGLISH))
                .isEmpty();
    }

    @ParameterizedTest
    @EnumSource(
            value = EventModality.class,
            names = {"PLANNED", "POSSIBLE", "DENIED"})
    void doesNotAnchorPastExpressionsForEventsThatHaveNotHappened(EventModality modality) {
        assertThat(resolver.resolve("last week", modality, ENGLISH)).isEmpty();
        assertThat(resolver.resolve("overnight", modality, ENGLISH)).isEmpty();
        assertThat(resolver.resolve("Monday night", modality, ENGLISH)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Monday night", "on Monday evening", "MONDAY."})
    void anchorsTheAnthropicPublicationRestatement(String expression) {
        var publication = new PublicationContext(Instant.parse("2026-12-01T19:19:33Z"), "en");

        assertThat(resolver.resolve(expression, EventModality.OCCURRED, publication))
                .contains(interval("2026-11-29T00:00:00Z", "2026-12-02T00:00:00Z"));
    }

    @Test
    void anchorsTheCurrentCalendarWeekForPlannedEvents() {
        assertThat(resolver.resolve("this week", EventModality.PLANNED, ENGLISH))
                .contains(interval("2026-11-01T00:00:00Z", "2026-11-10T00:00:00Z"));
        assertThat(resolver.resolve("this week", EventModality.POSSIBLE, ENGLISH))
                .isEmpty();
    }

    @Test
    void resolvesOnlyLanguagesWithADictionary() {
        var russian = new PublicationContext(THURSDAY, "ru");
        var englishRegion = new PublicationContext(THURSDAY, "EN-us");

        assertThat(resolver.resolve("last week", EventModality.OCCURRED, russian))
                .isEmpty();
        assertThat(resolver.resolve("last week", EventModality.OCCURRED, englishRegion))
                .contains(interval("2026-10-25T00:00:00Z", "2026-11-03T00:00:00Z"));
    }

    @Test
    void handlesWeekBoundariesOnWeekendsMondaysAndNewYear() {
        var sunday = new PublicationContext(Instant.parse("2026-11-08T09:00:00Z"), "en");
        var monday = new PublicationContext(Instant.parse("2026-11-02T00:30:00Z"), "en");
        var newYear = new PublicationContext(Instant.parse("2027-01-01T12:00:00Z"), "en");

        assertThat(resolver.resolve("this weekend", EventModality.OCCURRED, sunday))
                .contains(interval("2026-11-06T00:00:00Z", "2026-11-10T00:00:00Z"));
        assertThat(resolver.resolve("this week", EventModality.OCCURRED, monday))
                .contains(interval("2026-11-01T00:00:00Z", "2026-11-10T00:00:00Z"));
        assertThat(resolver.resolve("last week", EventModality.OCCURRED, monday))
                .contains(interval("2026-10-25T00:00:00Z", "2026-11-03T00:00:00Z"));
        assertThat(resolver.resolve("last week", EventModality.OCCURRED, newYear))
                .contains(interval("2026-12-20T00:00:00Z", "2026-12-29T00:00:00Z"));
    }

    @Test
    void resolvesMissingExpressionToNothing() {
        assertThat(resolver.resolve(null, EventModality.OCCURRED, ENGLISH)).isEmpty();
    }

    private static Stream<Arguments> dictionary() {
        var pastDay = new String[] {"2026-11-04T14:00:00Z", "2026-11-05T14:00:00Z"};
        var pastWeek = new String[] {"2026-10-28T14:00:00Z", "2026-11-05T14:00:00Z"};
        var pastMonth = new String[] {"2026-10-04T14:00:00Z", "2026-11-05T14:00:00Z"};
        var thisWeek = new String[] {"2026-11-01T00:00:00Z", "2026-11-10T00:00:00Z"};
        var lastWeek = new String[] {"2026-10-25T00:00:00Z", "2026-11-03T00:00:00Z"};
        var weekend = new String[] {"2026-10-30T00:00:00Z", "2026-11-03T00:00:00Z"};
        return Stream.of(
                row("now", pastDay),
                row("currently", pastDay),
                row("just", pastDay),
                row("just in", pastDay),
                row("as of writing", pastDay),
                row("at the time of writing", pastDay),
                row("intraday", pastDay),
                row("early trading", pastDay),
                row("afternoon trading", pastDay),
                row("in premarket trading", pastDay),
                row("during the session", pastDay),
                row("latest price snapshot", pastDay),
                row("overnight", pastDay),
                row("over the past day", pastDay),
                row("over the past 24 hours", pastDay),
                row("over 24 hours", pastDay),
                row("past week", pastWeek),
                row("over the past week", pastWeek),
                row("over the last week", pastWeek),
                row("over the prior week", pastWeek),
                row("over the past month", pastMonth),
                row("past month", pastMonth),
                row("this week", thisWeek),
                row("earlier this week", thisWeek),
                row("earlier in the week", thisWeek),
                row("the week", thisWeek),
                row("on the week", thisWeek),
                row("over the week", thisWeek),
                row("week", thisWeek),
                row("last week", lastWeek),
                row("the previous week", lastWeek),
                row("the prior week", lastWeek),
                row("weekend", weekend),
                row("this weekend", weekend),
                row("at the weekend", weekend),
                row("over the weekend", weekend));
    }

    private static Arguments row(String expression, String[] bounds) {
        return Arguments.of(expression, bounds[0], bounds[1]);
    }

    private static CanonicalTimeInterval interval(String start, String endExclusive) {
        return new CanonicalTimeInterval(Instant.parse(start), Instant.parse(endExclusive));
    }
}
