package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionProgressionPolicy;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.Collection;
import java.util.UUID;

final class CausalBenchmarkMentionSnapshotReader {
    private CausalBenchmarkMentionSnapshotReader() {}

    static CausalBenchmarkPreparationGate.MentionReadiness read(JdbcClient db, Collection<UUID> articleIds) {
        return db.sql("""
                SELECT count(*) AS mentions,
                       count(*) FILTER (WHERE EXISTS (
                           SELECT 1 FROM event_mention_classification_versions classification
                           WHERE classification.mention_id=mention.id AND classification.current
                       )) AS current_classifications,
                       count(*) FILTER (WHERE EXISTS (
                           SELECT 1 FROM event_mention_classification_versions classification
                           JOIN event_mention_embeddings embedding
                             ON embedding.mention_id=classification.mention_id
                            AND embedding.classification_version=classification.version
                           WHERE classification.mention_id=mention.id AND classification.current
                       )) AS current_embeddings,
                       count(*) FILTER (WHERE EXISTS (
                           SELECT 1 FROM event_mention_assignment_versions assignment
                           WHERE assignment.mention_id=mention.id AND assignment.current
                             AND assignment.state='ASSIGNED'
                       )) AS assigned_mentions,
                       count(*) FILTER (WHERE EXISTS (
                           SELECT 1 FROM event_mention_assignment_versions assignment
                           WHERE assignment.mention_id=mention.id AND assignment.current
                             AND assignment.state='UNASSIGNED'
                       )) AS unassigned_mentions,
                       count(*) FILTER (WHERE EXISTS (
                           SELECT 1 FROM event_mention_progression_decisions progression
                           WHERE progression.mention_id=mention.id
                             AND progression.policy_version=:progressionPolicy
                             AND progression.disposition='RETAIN_ONLY'
                       )) AS retained_mentions,
                       count(*) FILTER (WHERE EXISTS (
                           SELECT 1 FROM event_mention_assignment_versions assignment
                           WHERE assignment.mention_id=mention.id AND assignment.current
                             AND assignment.state='TECHNICAL_BLOCKED'
                       )) AS technical_blocked_mentions
                FROM event_mentions mention
                JOIN event_extraction_runs run ON run.id=mention.extraction_run_id
                WHERE run.article_id IN (:articleIds)
                """)
                .param("articleIds", articleIds)
                .param("progressionPolicy", EventMentionProgressionPolicy.VERSION)
                .query((row, number) -> new CausalBenchmarkPreparationGate.MentionReadiness(
                        row.getLong("mentions"),
                        row.getLong("current_classifications"),
                        row.getLong("current_embeddings"),
                        row.getLong("assigned_mentions"),
                        row.getLong("unassigned_mentions"),
                        row.getLong("retained_mentions"),
                        row.getLong("technical_blocked_mentions")))
                .single();
    }
}
