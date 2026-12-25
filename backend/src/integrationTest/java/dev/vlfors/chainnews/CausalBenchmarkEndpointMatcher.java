package dev.vlfors.chainnews;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.time.Instant;

/**
 * REL-127 offline endpoint identity. It requires the same source plus grounded statement coverage; canonical type
 * never creates identity, but a caller may use reported compatibility to break a tie between grounded matches.
 */
final class CausalBenchmarkEndpointMatcher {
    private static final Set<String> STOP = Set.of(
            "a", "an", "the", "of", "to", "in", "on", "for", "and", "its", "it", "was", "is", "were", "be", "by",
            "from", "that", "this", "as", "at");

    record Gold(
            UUID articleId,
            Set<String> optionalTypes,
            List<String> statements,
            Set<String> participants,
            Instant timeStart,
            Instant timeEnd,
            Set<String> provenanceFingerprints) {
        Gold(UUID articleId, Set<String> optionalTypes, List<String> statements) {
            this(articleId, optionalTypes, statements, Set.of(), null, null, Set.of());
        }

        Gold {
            Objects.requireNonNull(articleId);
            optionalTypes = Set.copyOf(optionalTypes);
            statements = List.copyOf(statements);
            participants = normalized(participants);
            provenanceFingerprints = Set.copyOf(provenanceFingerprints);
            if (statements.isEmpty()) throw new IllegalArgumentException("gold statements must not be empty");
            if (timeStart != null && timeEnd != null && timeEnd.isBefore(timeStart)) {
                throw new IllegalArgumentException("gold time interval is inverted");
            }
            if (provenanceFingerprints.stream().anyMatch(value -> !value.matches("[0-9a-f]{64}"))) {
                throw new IllegalArgumentException("gold provenance fingerprint is invalid");
            }
        }
    }

    record Observed(
            String endpointId,
            UUID articleId,
            String canonicalType,
            String rawTypeLabel,
            String statement,
            String provenanceFingerprint,
            Set<String> participants,
            Instant timeStart,
            Instant timeEnd) {
        Observed(
                String endpointId,
                UUID articleId,
                String canonicalType,
                String rawTypeLabel,
                String statement,
                String provenanceFingerprint) {
            this(
                    endpointId,
                    articleId,
                    canonicalType,
                    rawTypeLabel,
                    statement,
                    provenanceFingerprint,
                    Set.of(),
                    null,
                    null);
        }

        Observed {
            Objects.requireNonNull(endpointId);
            Objects.requireNonNull(articleId);
            Objects.requireNonNull(statement);
            participants = normalized(participants);
            if (provenanceFingerprint == null || !provenanceFingerprint.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("grounded provenance fingerprint is required");
            }
            if (timeStart != null && timeEnd != null && timeEnd.isBefore(timeStart)) {
                throw new IllegalArgumentException("observed time interval is inverted");
            }
        }
    }

    record Match(
            boolean matched,
            boolean categoryCompatible,
            double statementCoverage,
            boolean participantsCompatible,
            boolean timeCompatible,
            boolean evidenceCompatible) {}

    private CausalBenchmarkEndpointMatcher() {}

    static Match match(Gold gold, Observed observed) {
        if (!gold.articleId().equals(observed.articleId())) {
            return new Match(false, false, 0, false, false, false);
        }
        var category = observed.canonicalType() != null && gold.optionalTypes().contains(observed.canonicalType());
        var coverage = gold.statements().stream()
                .mapToDouble(statement -> coverage(statement, observed.statement()))
                .max()
                .orElse(0);
        var participants =
                gold.participants().isEmpty() || observed.participants().containsAll(gold.participants());
        var time = timeCompatible(gold, observed);
        var evidence = gold.provenanceFingerprints().isEmpty()
                || gold.provenanceFingerprints().contains(observed.provenanceFingerprint());
        return new Match(
                coverage >= 0.60 && participants && time && evidence, category, coverage, participants, time, evidence);
    }

    static List<Observed> matching(Gold gold, List<Observed> observed) {
        return observed.stream()
                .filter(endpoint -> match(gold, endpoint).matched())
                .toList();
    }

    static boolean containsEndpoint(List<String> endpointIds, Object selected) {
        if (selected == null) return false;
        var selectedId = endpointUuid(String.valueOf(selected));
        return endpointIds.stream()
                .map(CausalBenchmarkEndpointMatcher::endpointUuid)
                .anyMatch(selectedId::equals);
    }

    private static UUID endpointUuid(String value) {
        return UUID.fromString(value.startsWith("mention:") ? value.substring("mention:".length()) : value);
    }

    private static double coverage(String expected, String actual) {
        var expectedTokens = tokens(expected);
        var actualTokens = tokens(actual);
        if (expectedTokens.isEmpty() || actualTokens.isEmpty()) return 0;
        var shared = new LinkedHashSet<>(expectedTokens);
        shared.retainAll(actualTokens);
        var required = Math.min(2, expectedTokens.size());
        if (shared.size() < required) return 0;
        return (double) shared.size() / expectedTokens.size();
    }

    private static Set<String> tokens(String value) {
        var result = new LinkedHashSet<String>();
        Arrays.stream(value.toLowerCase(Locale.ROOT)
                        .replaceAll("[^\\p{L}\\p{N}]+", " ")
                        .trim()
                        .split("\\s+"))
                .map(CausalBenchmarkEndpointMatcher::singular)
                .filter(token -> !token.isBlank() && !STOP.contains(token))
                .forEach(result::add);
        return result;
    }

    private static Set<String> normalized(Set<String> values) {
        var result = new LinkedHashSet<String>();
        for (var value : Objects.requireNonNull(values)) result.addAll(tokens(value));
        return Set.copyOf(result);
    }

    private static boolean timeCompatible(Gold gold, Observed observed) {
        if (gold.timeStart() == null && gold.timeEnd() == null) return true;
        if (observed.timeStart() == null && observed.timeEnd() == null) return false;
        var goldStart = gold.timeStart() == null ? Instant.MIN : gold.timeStart();
        var goldEnd = gold.timeEnd() == null ? Instant.MAX : gold.timeEnd();
        var observedStart = observed.timeStart() == null ? Instant.MIN : observed.timeStart();
        var observedEnd = observed.timeEnd() == null ? Instant.MAX : observed.timeEnd();
        return !observedEnd.isBefore(goldStart) && !goldEnd.isBefore(observedStart);
    }

    private static String singular(String token) {
        return token.length() > 3 && token.endsWith("s") && !token.endsWith("ss")
                ? token.substring(0, token.length() - 1)
                : token;
    }
}
