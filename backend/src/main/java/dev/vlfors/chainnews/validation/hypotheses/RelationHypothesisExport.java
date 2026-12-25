package dev.vlfors.chainnews.validation.hypotheses;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Current authoritative hypothesis state for a rebuildable graph projection. */
public interface RelationHypothesisExport {
    int MAX_PAGE_SIZE = 1_000;

    List<Item> latest();

    /** Current snapshot of one hypothesis. The JDBC adapter does not scan {@link #latest()}. */
    default Optional<Item> find(UUID hypothesisId) {
        Objects.requireNonNull(hypothesisId, "hypothesisId");
        return latest().stream()
                .filter(item -> hypothesisId.equals(item.hypothesisId()))
                .findFirst();
    }

    default Handle open() {
        return new Handle("compat", "compat", Instant.now(), Instant.MAX);
    }

    default Page read(String exportId, String cursor, int pageSize) {
        if (pageSize <= 0 || pageSize > MAX_PAGE_SIZE) throw new IllegalArgumentException("page size out of bounds");
        var after = cursor == null ? new UUID(0, 0) : UUID.fromString(cursor);
        var all = latest().stream()
                .filter(it -> it.hypothesisId().toString().compareTo(after.toString()) > 0)
                .sorted(Comparator.comparing(it -> it.hypothesisId().toString()))
                .limit(pageSize + 1L)
                .toList();
        var more = all.size() > pageSize;
        var items = more ? all.subList(0, pageSize) : all;
        return new Page(
                exportId, "compat", items, more ? items.getLast().hypothesisId().toString() : null);
    }

    default void close(String exportId) {}

    record Handle(String exportId, String watermark, Instant openedAt, Instant expiresAt) {}

    record Page(String exportId, String watermark, List<Item> items, String nextCursor) {
        public Page {
            items = List.copyOf(items);
        }
    }

    record Item(
            UUID hypothesisId,
            UUID candidateId,
            UUID sourceEventId,
            UUID targetEventId,
            String origin,
            boolean active,
            long hypothesisVersion,
            String inputFingerprint,
            String analysisConclusion,
            UUID latestDecisionId,
            long latestDecisionVersion,
            String status,
            String decisionOutcome,
            String authority,
            List<String> reasonCodes,
            String recommendedRelationType,
            String acceptedRelationType,
            Instant updatedAt) {
        public Item {
            reasonCodes = List.copyOf(reasonCodes);
        }
    }
}
