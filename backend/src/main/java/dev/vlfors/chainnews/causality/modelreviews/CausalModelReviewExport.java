package dev.vlfors.chainnews.causality.modelreviews;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Public PostgreSQL export of the latest model review per hypothesis for graph rebuilds. */
public interface CausalModelReviewExport {
    int MAX_PAGE_SIZE = 1_000;

    List<Item> latest();

    /** Latest review of one hypothesis, when any review has been recorded. */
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

    /** Finds the latest reviews for one hypothesis page in the open export snapshot. */
    default Map<UUID, Item> findInSnapshot(String exportId, List<UUID> hypothesisIds) {
        if (hypothesisIds.size() > MAX_PAGE_SIZE) throw new IllegalArgumentException("page size out of bounds");
        if (hypothesisIds.isEmpty()) return Map.of();
        var ids = Set.copyOf(hypothesisIds);
        var found = new HashMap<UUID, Item>();
        String cursor = null;
        do {
            var page = read(exportId, cursor, MAX_PAGE_SIZE);
            for (var item : page.items()) {
                if (ids.contains(item.hypothesisId())) found.put(item.hypothesisId(), item);
            }
            cursor = page.nextCursor();
        } while (cursor != null && found.size() < ids.size());
        return Map.copyOf(found);
    }

    default void close(String exportId) {}

    record Handle(String exportId, String watermark, Instant openedAt, Instant expiresAt) {}

    record Page(String exportId, String watermark, List<Item> items, String nextCursor) {
        public Page {
            items = List.copyOf(items);
        }
    }

    record Item(
            UUID reviewId,
            UUID hypothesisId,
            UUID candidateId,
            UUID sourceEventId,
            UUID targetEventId,
            String tier,
            String model,
            String inputFingerprint,
            long reviewCount,
            String outcome,
            String relationType,
            Double confidence,
            List<String> escalationReasonCodes,
            List<String> decisionReasonCodes,
            List<String> hardBlockCodes,
            List<String> evidenceIds,
            String temporalBasis,
            String mechanismStatus,
            String alternativeCauseAssessment,
            String rationale,
            Instant reviewedAt,
            boolean pendingSol) {
        public Item {
            escalationReasonCodes = List.copyOf(escalationReasonCodes);
            decisionReasonCodes = List.copyOf(decisionReasonCodes);
            hardBlockCodes = List.copyOf(hardBlockCodes);
            evidenceIds = List.copyOf(evidenceIds);
        }
    }
}
