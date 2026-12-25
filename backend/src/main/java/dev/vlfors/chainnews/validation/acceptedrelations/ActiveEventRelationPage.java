package dev.vlfors.chainnews.validation.acceptedrelations;

import java.util.List;

/**
 * One deterministic page of the active set; {@code nextCursor} is null after the last page.
 * {@code pageFingerprint} is a SHA-256 over the ordered projection headers of the items.
 */
public record ActiveEventRelationPage(
        String exportId, String watermark, List<EventRelationView> items, String pageFingerprint, String nextCursor) {
    public ActiveEventRelationPage {
        items = List.copyOf(items);
    }
}
