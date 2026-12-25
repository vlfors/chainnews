package dev.vlfors.chainnews.events.graphprojection;

import java.util.List;

/**
 * One deterministic page; {@code nextCursor} is null after the last page. {@code pageFingerprint} is a
 * SHA-256 over the ordered {@code eventId:snapshotVersion:snapshotFingerprint} of the items.
 */
public record EventGraphSnapshotPage(
        String exportId, String watermark, List<EventGraphSnapshot> items, String pageFingerprint, String nextCursor) {
    public EventGraphSnapshotPage {
        items = List.copyOf(items);
    }
}
