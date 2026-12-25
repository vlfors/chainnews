package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Persisted diagnostics for the REL-119 per-segment coverage ledger. */
public record CoverageAudit(
        String version, Status status, List<CoverageLedgerEntryDraft> entries, List<String> violations) {
    public static final String VERSION = "event-coverage-audit-v1";
    private static final Set<String> DISPOSITIONS = Set.of("PROPERTY", "OPINION", "DUPLICATE", "NO_EVENT");

    public CoverageAudit {
        entries = List.copyOf(entries);
        violations = List.copyOf(violations);
    }

    public static CoverageAudit notRun() {
        return new CoverageAudit(VERSION, Status.NOT_RUN, List.of(), List.of());
    }

    public static CoverageAudit unavailable(String reason) {
        return new CoverageAudit(VERSION, Status.UNAVAILABLE, List.of(), List.of(reason));
    }

    public static CoverageAudit validate(List<CoverageLedgerEntryDraft> entries, List<ArticleSegment> segments) {
        var violations = new ArrayList<String>();
        var expected = new HashSet<String>();
        segments.forEach(segment -> expected.add(segment.id()));
        var seen = new HashSet<String>();
        for (var index = 0; index < entries.size(); index++) {
            var entry = entries.get(index);
            if (entry == null || entry.segmentId() == null || entry.segmentId().isBlank()) {
                violations.add("entry " + index + " has no segmentId");
                continue;
            }
            if (!expected.contains(entry.segmentId())) {
                violations.add("entry " + index + " references unknown segment " + entry.segmentId());
            }
            if (!seen.add(entry.segmentId())) {
                violations.add("segment " + entry.segmentId() + " occurs more than once");
            }
            if (entry.eventKeys() == null || entry.ignoredClaims() == null) {
                violations.add("entry " + index + " has incomplete dispositions");
                continue;
            }
            if (entry.eventKeys().isEmpty() && entry.ignoredClaims().isEmpty()) {
                violations.add("entry " + index + " has no event or exclusion disposition");
            }
            for (var disposition : entry.ignoredClaims()) {
                if (disposition == null || !DISPOSITIONS.contains(disposition)) {
                    violations.add("entry " + index + " has unsupported disposition");
                }
            }
        }
        expected.stream()
                .filter(segment -> !seen.contains(segment))
                .sorted()
                .forEach(segment -> violations.add("missing segment " + segment));
        return new CoverageAudit(VERSION, violations.isEmpty() ? Status.COMPLETE : Status.INVALID, entries, violations);
    }

    public enum Status {
        NOT_RUN,
        COMPLETE,
        INVALID,
        UNAVAILABLE
    }
}
