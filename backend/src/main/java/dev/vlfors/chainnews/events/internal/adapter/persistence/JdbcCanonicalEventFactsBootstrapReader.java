package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFactsBootstrapReader;
import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFactsPage;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

@Component
class JdbcCanonicalEventFactsBootstrapReader implements CanonicalEventFactsBootstrapReader {
    private final CanonicalEventFactsView view;

    JdbcCanonicalEventFactsBootstrapReader(CanonicalEventFactsView view) {
        this.view = view;
    }

    /** Each Event is versioned in its own short transaction; the page holds no locks. */
    @Override
    public CanonicalEventFactsPage readAfter(String cursor, int pageSize) {
        if (pageSize <= 0 || pageSize > 1000) throw new IllegalArgumentException("pageSize must be within [1,1000]");
        var after = cursor == null || cursor.isBlank() ? new UUID(0, 0) : UUID.fromString(cursor);
        var ids = view.idsAfter(after, pageSize + 1);
        var hasNext = ids.size() > pageSize;
        var pageIds = hasNext ? ids.subList(0, pageSize) : ids;
        var items = pageIds.stream()
                .map(view::findVersioned)
                .flatMap(Optional::stream)
                .toList();
        var next = hasNext && !pageIds.isEmpty() ? pageIds.getLast().toString() : null;
        return new CanonicalEventFactsPage(items, next);
    }
}
