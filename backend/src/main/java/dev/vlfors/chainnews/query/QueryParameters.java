package dev.vlfors.chainnews.query;

import dev.vlfors.chainnews.events.PublicEventReader;
import dev.vlfors.chainnews.events.candidatefacts.CandidateEventType;
import dev.vlfors.chainnews.validation.acceptedrelations.PublishedChainReader.ParticipationRole;

import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class QueryParameters {
    private static final Pattern UUID_FORMAT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern SPACES = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Set<String> LIFECYCLE = Set.of("PLANNED", "ONGOING", "OCCURRED");
    private static final Set<String> TYPES =
            Arrays.stream(CandidateEventType.values()).map(Enum::name).collect(Collectors.toUnmodifiableSet());
    private static final Set<String> EVENT_PARAMETERS =
            Set.of("q", "type", "lifecycleStatus", "entityId", "from", "to", "cursor", "limit");
    private static final Set<String> CHAIN_PARAMETERS = Set.of("sourceEventId", "targetEventId", "cursor", "limit");
    private static final Set<String> MEMBERSHIP_PARAMETERS = Set.of("role", "cursor", "limit");

    private final Map<String, String[]> parameters;

    QueryParameters(Map<String, String[]> parameters) {
        this.parameters = parameters;
    }

    EventSearch events() {
        requireKeys(EVENT_PARAMETERS);
        String query = normalizeSearch(first("q"));
        String type = allowed(first("type"), TYPES);
        String lifecycle = allowed(first("lifecycleStatus"), LIFECYCLE);
        UUID entity = optionalUuid(first("entityId"));
        Instant from = utc(first("from"));
        Instant to = utc(first("to"));
        if ((from == null) != (to == null)
                || from != null
                        && (!from.isBefore(to) || Duration.between(from, to).compareTo(Duration.ofDays(366)) > 0)) {
            throw invalid();
        }
        return new EventSearch(
                new PublicEventReader.Search(query, type, lifecycle, entity, from, to),
                page("events", query, type, lifecycle, entity, from, to));
    }

    ChainSearch chains() {
        requireKeys(CHAIN_PARAMETERS);
        UUID source = optionalUuid(first("sourceEventId"));
        UUID target = optionalUuid(first("targetEventId"));
        return new ChainSearch(source, target, null, null, page("chains", source, target));
    }

    ChainSearch memberships(String id) {
        requireKeys(MEMBERSHIP_PARAMETERS);
        UUID eventId = uuid(id);
        ParticipationRole role = participationRole(first("role"));
        return new ChainSearch(null, null, eventId, role, page("event-chains", eventId, role));
    }

    UUID chain(String id) {
        requireKeys(Set.of());
        return uuid(id);
    }

    private Page page(String route, Object... filters) {
        String value = first("limit");
        int limit = 20;
        if (value != null) {
            try {
                limit = Integer.parseInt(value);
            } catch (NumberFormatException exception) {
                throw invalid();
            }
            if (limit < 1 || limit > 50) {
                throw invalid();
            }
        }
        String scope = "public-v1\0" + route + "\0" + limit + "\0"
                + Arrays.stream(filters)
                        .map(filter -> filter == null ? "" : filter.toString())
                        .collect(Collectors.joining("\0"));
        return new Page(limit, first("cursor"), scope);
    }

    private void requireKeys(Set<String> allowed) {
        if (parameters.entrySet().stream()
                .anyMatch(entry -> !allowed.contains(entry.getKey()) || entry.getValue().length != 1)) {
            throw invalid();
        }
    }

    private String first(String name) {
        String[] values = parameters.get(name);
        return values == null ? null : values[0];
    }

    private static String normalizeSearch(String value) {
        if (value == null) {
            return null;
        }
        String normalized = SPACES.matcher(Normalizer.normalize(value, Normalizer.Form.NFC))
                .replaceAll(" ")
                .strip();
        int length = normalized.codePointCount(0, normalized.length());
        if (length < 2 || length > 128 || normalized.codePoints().anyMatch(Character::isISOControl)) {
            throw invalid();
        }
        return normalized;
    }

    private static String allowed(String value, Set<String> allowed) {
        if (value != null && !allowed.contains(value)) {
            throw invalid();
        }
        return value;
    }

    private static UUID optionalUuid(String value) {
        return value == null ? null : uuid(value);
    }

    private static UUID uuid(String value) {
        if (!UUID_FORMAT.matcher(value).matches()) {
            throw invalid();
        }
        return UUID.fromString(value);
    }

    private static Instant utc(String value) {
        if (value == null) {
            return null;
        }
        if (!value.endsWith("Z") && !value.endsWith("+00:00")) {
            throw invalid();
        }
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException exception) {
            throw invalid();
        }
    }

    private static ParticipationRole participationRole(String value) {
        if (value == null) {
            return null;
        }
        try {
            return ParticipationRole.valueOf(value);
        } catch (IllegalArgumentException exception) {
            throw invalid();
        }
    }

    private static QueryFailure invalid() {
        return new QueryFailure(QueryFailure.Code.INVALID_REQUEST);
    }

    record Page(int limit, String token, String scope) {}

    record EventSearch(PublicEventReader.Search search, Page page) {}

    record ChainSearch(UUID source, UUID target, UUID participant, ParticipationRole role, Page page) {}
}
