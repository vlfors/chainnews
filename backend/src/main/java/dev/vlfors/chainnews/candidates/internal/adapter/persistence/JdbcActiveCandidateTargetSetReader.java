package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.targetsets.ActiveCandidateTargetSetPage;
import dev.vlfors.chainnews.candidates.targetsets.ActiveCandidateTargetSetReader;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/** Pages over targets with an active run; the bootstrap messageId is left to the consumer. */
@Component
class JdbcActiveCandidateTargetSetReader implements ActiveCandidateTargetSetReader {
    private final JdbcClient jdbc;
    private final CandidateTargetSetLoader loader;

    JdbcActiveCandidateTargetSetReader(JdbcClient jdbc, CandidateTargetSetLoader loader) {
        this.jdbc = jdbc;
        this.loader = loader;
    }

    @Override
    @Transactional(readOnly = true)
    public ActiveCandidateTargetSetPage readAfter(String cursor, int pageSize) {
        if (pageSize <= 0 || pageSize > 1000) throw new IllegalArgumentException("pageSize must be within [1,1000]");
        var after = cursor == null || cursor.isBlank() ? new UUID(0, 0) : UUID.fromString(cursor);
        var rows = jdbc.sql("""
                SELECT target_event_id, active_run_id FROM candidate_target_state
                WHERE active_run_id IS NOT NULL AND target_event_id > :cursor
                ORDER BY target_event_id LIMIT :limit
                """)
                .param("cursor", after)
                .param("limit", pageSize + 1)
                .query((row, number) -> new Active(
                        row.getObject("target_event_id", UUID.class), row.getObject("active_run_id", UUID.class)))
                .list();
        var hasNext = rows.size() > pageSize;
        var page = hasNext ? rows.subList(0, pageSize) : rows;
        var items = page.stream()
                .map(it -> loader.load(it.runId(), null))
                .flatMap(Optional::stream)
                .toList();
        return new ActiveCandidateTargetSetPage(
                items, hasNext ? page.getLast().targetId().toString() : null);
    }

    private record Active(UUID targetId, UUID runId) {}
}
