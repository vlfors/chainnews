package dev.vlfors.chainnews.events.graphprojection;

import java.time.Instant;
import java.util.List;
import java.util.HashSet;
import java.util.UUID;

/** Safe, immutable Event subgraph used by the rebuildable graph projection. */
public record EventGraphSnapshot(
        EventNode event,
        List<EntityNode> entities,
        List<ArticleNode> articles,
        List<SourceNode> sources,
        List<ReportEdge> reports,
        List<MentionEdge> mentions,
        List<InvolvesEdge> involves,
        long snapshotVersion,
        String snapshotFingerprint) {
    public EventGraphSnapshot {
        entities = List.copyOf(entities);
        articles = List.copyOf(articles);
        sources = List.copyOf(sources);
        reports = List.copyOf(reports);
        mentions = List.copyOf(mentions);
        involves = List.copyOf(involves);
        if (snapshotVersion <= 0) throw new IllegalArgumentException("snapshotVersion must be positive");
        if (snapshotFingerprint == null || !snapshotFingerprint.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("snapshotFingerprint must be SHA-256");
        }
        requireUnique(
                reports.stream().map(it -> it.articleId() + ":" + it.eventId()).toList(), "REPORTS");
        // One mention may name several entities, or one entity in several roles.
        requireUnique(
                mentions.stream()
                        .map(it -> it.mentionId() + ":" + it.entityId() + ":" + it.role())
                        .toList(),
                "MENTIONS");
        requireUnique(
                involves.stream()
                        .map(it -> it.eventId() + ":" + it.entityId() + ":" + it.role())
                        .toList(),
                "INVOLVES");
    }

    /** Backwards-compatible constructor for fixtures; production snapshots provide canonical INVOLVES explicitly. */
    public EventGraphSnapshot(
            EventNode event,
            List<EntityNode> entities,
            List<ArticleNode> articles,
            List<SourceNode> sources,
            List<ReportEdge> reports,
            List<MentionEdge> mentions,
            long snapshotVersion,
            String snapshotFingerprint) {
        this(
                event,
                entities,
                articles,
                sources,
                reports,
                mentions,
                mentions.stream()
                        .map(it -> new InvolvesEdge(it.eventId(), it.entityId(), it.role()))
                        .distinct()
                        .toList(),
                snapshotVersion,
                snapshotFingerprint);
    }

    private static void requireUnique(List<String> keys, String edge) {
        if (new HashSet<>(keys).size() != keys.size()) {
            throw new IllegalArgumentException("duplicate/conflicting " + edge + " edge");
        }
    }

    public record EventNode(
            UUID eventId,
            String canonicalType,
            String lifecycleStatus,
            Instant startedAt,
            Instant endedAt,
            String timeGranularity,
            String canonicalTitle,
            String canonicalDescription,
            long eventFactsVersion,
            long membershipVersion) {}

    public record EntityNode(UUID entityId, String entityType, String displayName, long sourceVersion) {}

    public record ArticleNode(
            UUID articleId,
            String canonicalUrl,
            String title,
            Instant publishedAt,
            String language,
            String sourceKey) {}

    public record SourceNode(String sourceKey, String displayName) {}

    public record ReportEdge(UUID articleId, UUID eventId, List<UUID> mentionIds) {
        public ReportEdge {
            mentionIds = List.copyOf(mentionIds);
        }
    }

    public record MentionEdge(UUID articleId, UUID entityId, UUID mentionId, UUID eventId, String role) {}

    public record InvolvesEdge(UUID eventId, UUID entityId, String role) {}
}
