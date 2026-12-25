package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;

/**
 * Deterministic evidence tiers: round-robin over publishers (by key), each publisher's items
 * by publication time and provenance fingerprint. One publisher never crowds out the others,
 * and the STANDARD tier is a prefix of the PREMIUM tier.
 */
public final class EvidenceSelectionPolicy {
    private static final Comparator<EvidenceItem> WITHIN_PUBLISHER =
            Comparator.comparing(EvidenceItem::publishedAt).thenComparing(EvidenceItem::provenanceFingerprint);

    private EvidenceSelectionPolicy() {}

    public static List<EvidenceItem> ordered(List<EvidenceItem> items) {
        var byPublisher = new TreeMap<String, List<EvidenceItem>>();
        for (var item : items)
            byPublisher
                    .computeIfAbsent(item.publisher(), key -> new ArrayList<>())
                    .add(item);
        byPublisher.values().forEach(list -> list.sort(WITHIN_PUBLISHER));
        var result = new ArrayList<EvidenceItem>(items.size());
        for (int round = 0; result.size() < items.size(); round++) {
            for (var list : byPublisher.values()) if (round < list.size()) result.add(list.get(round));
        }
        return List.copyOf(result);
    }

    public static List<EvidenceItem> select(List<EvidenceItem> items, int limit) {
        var ordered = ordered(items);
        return ordered.subList(0, Math.min(limit, ordered.size()));
    }
}
