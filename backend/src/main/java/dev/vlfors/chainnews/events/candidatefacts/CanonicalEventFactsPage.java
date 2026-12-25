package dev.vlfors.chainnews.events.candidatefacts;

import java.util.List;

public record CanonicalEventFactsPage(List<CanonicalEventFacts> items, String nextCursor) {
    public CanonicalEventFactsPage {
        items = List.copyOf(items);
    }
}
