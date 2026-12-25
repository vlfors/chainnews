package dev.vlfors.chainnews.events.internal.application.resolution.time;

import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Deterministic interpretation of relative time expressions anchored on the
 * article publication time.
 *
 * <p>Only whole expressions from a closed per-language dictionary or weekday grammar are
 * resolved; anything else stays unbounded. Calendar weeks are ISO weeks in
 * UTC. Day-aligned bounds are widened by one day on each side because the
 * publisher time zone is unknown; a wider interval can only make an order
 * indeterminate, never invent one.</p>
 */
final class RelativeEventTimeResolver {

    private static final Duration DAY = Duration.ofDays(1);
    private static final Pattern ENGLISH_WEEKDAY =
            Pattern.compile("(?:on )?(monday|tuesday|wednesday|thursday|friday|saturday|sunday)"
                    + "(?: morning| afternoon| evening| night)?");
    private static final Set<EventModality> PAST_OR_PRESENT = Set.of(EventModality.OCCURRED, EventModality.ONGOING);
    private static final Set<EventModality> ANY_SCHEDULED =
            Set.of(EventModality.OCCURRED, EventModality.ONGOING, EventModality.PLANNED);

    enum Anchor {
        /** The 24 hours before publication. */
        PAST_DAY(PAST_OR_PRESENT),
        /** The rolling week before publication. */
        PAST_WEEK(PAST_OR_PRESENT),
        /** The rolling month before publication. */
        PAST_MONTH(PAST_OR_PRESENT),
        /** The calendar week that contains the publication day. */
        CALENDAR_WEEK(ANY_SCHEDULED),
        /** The calendar week before the publication week. */
        PREVIOUS_WEEK(PAST_OR_PRESENT),
        /** The latest weekend that started on or before the publication day. */
        RECENT_WEEKEND(PAST_OR_PRESENT);

        private final Set<EventModality> modalities;

        Anchor(Set<EventModality> modalities) {
            this.modalities = modalities;
        }
    }

    private static final Map<String, Map<String, Anchor>> DICTIONARIES = Map.of(
            "en",
            Map.ofEntries(
                    Map.entry("now", Anchor.PAST_DAY),
                    Map.entry("currently", Anchor.PAST_DAY),
                    Map.entry("just", Anchor.PAST_DAY),
                    Map.entry("just in", Anchor.PAST_DAY),
                    Map.entry("as of writing", Anchor.PAST_DAY),
                    Map.entry("at the time of writing", Anchor.PAST_DAY),
                    Map.entry("at press time", Anchor.PAST_DAY),
                    Map.entry("intraday", Anchor.PAST_DAY),
                    Map.entry("early trading", Anchor.PAST_DAY),
                    Map.entry("in early trading", Anchor.PAST_DAY),
                    Map.entry("afternoon trading", Anchor.PAST_DAY),
                    Map.entry("in afternoon trading", Anchor.PAST_DAY),
                    Map.entry("premarket trading", Anchor.PAST_DAY),
                    Map.entry("in premarket trading", Anchor.PAST_DAY),
                    Map.entry("during the session", Anchor.PAST_DAY),
                    Map.entry("latest price snapshot", Anchor.PAST_DAY),
                    Map.entry("overnight", Anchor.PAST_DAY),
                    Map.entry("past day", Anchor.PAST_DAY),
                    Map.entry("over the past day", Anchor.PAST_DAY),
                    Map.entry("past 24 hours", Anchor.PAST_DAY),
                    Map.entry("over 24 hours", Anchor.PAST_DAY),
                    Map.entry("in the past 24 hours", Anchor.PAST_DAY),
                    Map.entry("over the past 24 hours", Anchor.PAST_DAY),
                    Map.entry("over the last 24 hours", Anchor.PAST_DAY),
                    Map.entry("past week", Anchor.PAST_WEEK),
                    Map.entry("in the past week", Anchor.PAST_WEEK),
                    Map.entry("over the past week", Anchor.PAST_WEEK),
                    Map.entry("over the last week", Anchor.PAST_WEEK),
                    Map.entry("over the prior week", Anchor.PAST_WEEK),
                    Map.entry("past month", Anchor.PAST_MONTH),
                    Map.entry("in the past month", Anchor.PAST_MONTH),
                    Map.entry("over the past month", Anchor.PAST_MONTH),
                    Map.entry("over the last month", Anchor.PAST_MONTH),
                    Map.entry("this week", Anchor.CALENDAR_WEEK),
                    Map.entry("earlier this week", Anchor.CALENDAR_WEEK),
                    Map.entry("earlier in the week", Anchor.CALENDAR_WEEK),
                    Map.entry("the week", Anchor.CALENDAR_WEEK),
                    Map.entry("on the week", Anchor.CALENDAR_WEEK),
                    Map.entry("over the week", Anchor.CALENDAR_WEEK),
                    Map.entry("week", Anchor.CALENDAR_WEEK),
                    Map.entry("last week", Anchor.PREVIOUS_WEEK),
                    Map.entry("the previous week", Anchor.PREVIOUS_WEEK),
                    Map.entry("the prior week", Anchor.PREVIOUS_WEEK),
                    Map.entry("weekend", Anchor.RECENT_WEEKEND),
                    Map.entry("this weekend", Anchor.RECENT_WEEKEND),
                    Map.entry("at the weekend", Anchor.RECENT_WEEKEND),
                    Map.entry("over the weekend", Anchor.RECENT_WEEKEND)));

    Optional<CanonicalTimeInterval> resolve(String expression, EventModality modality, PublicationContext publication) {
        Objects.requireNonNull(modality, "modality must not be null");
        Objects.requireNonNull(publication, "publication must not be null");
        if (expression == null) {
            return Optional.empty();
        }
        var language = baseLanguage(publication.language());
        var dictionary = DICTIONARIES.get(language);
        if (dictionary == null) {
            return Optional.empty();
        }
        var phrase = canonicalPhrase(expression);
        var anchor = dictionary.get(phrase);
        if (anchor != null) {
            return anchor.modalities.contains(modality)
                    ? Optional.of(interval(anchor, publication.publishedAt()))
                    : Optional.empty();
        }
        if (!"en".equals(language) || !PAST_OR_PRESENT.contains(modality)) {
            return Optional.empty();
        }
        var weekday = ENGLISH_WEEKDAY.matcher(phrase);
        if (!weekday.matches()) return Optional.empty();
        var namedDay = DayOfWeek.valueOf(weekday.group(1).toUpperCase(Locale.ROOT));
        var day = publication
                .publishedAt()
                .atOffset(ZoneOffset.UTC)
                .toLocalDate()
                .with(TemporalAdjusters.previousOrSame(namedDay));
        return Optional.of(days(day, day.plusDays(1)));
    }

    static CanonicalTimeInterval interval(Anchor anchor, Instant publishedAt) {
        var day = publishedAt.atOffset(ZoneOffset.UTC).toLocalDate();
        var monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        return switch (anchor) {
            case PAST_DAY -> new CanonicalTimeInterval(publishedAt.minus(DAY), publishedAt);
            case PAST_WEEK -> new CanonicalTimeInterval(publishedAt.minus(Duration.ofDays(8)), publishedAt);
            case PAST_MONTH ->
                new CanonicalTimeInterval(
                        publishedAt
                                .atOffset(ZoneOffset.UTC)
                                .minusMonths(1)
                                .minusDays(1)
                                .toInstant(),
                        publishedAt);
            case CALENDAR_WEEK -> days(monday, monday.plusDays(7));
            case PREVIOUS_WEEK -> days(monday.minusDays(7), monday);
            case RECENT_WEEKEND -> {
                var saturday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.SATURDAY));
                yield days(saturday, saturday.plusDays(2));
            }
        };
    }

    /** {@code [startDay - 1, endDayExclusive + 1)} in UTC. */
    private static CanonicalTimeInterval days(LocalDate startDay, LocalDate endDayExclusive) {
        return new CanonicalTimeInterval(
                startDay.minusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant(),
                endDayExclusive.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant());
    }

    private static String baseLanguage(String language) {
        var separator = language.indexOf('-');
        return separator < 0 ? language : language.substring(0, separator);
    }

    static String canonicalPhrase(String expression) {
        return expression
                .replace('’', '\'')
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ")
                .strip()
                .replaceAll("[.,;:!]+$", "");
    }
}
