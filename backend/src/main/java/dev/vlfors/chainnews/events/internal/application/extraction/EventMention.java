package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A validated, source-bound assertion made by an article. It represents an
 * event mention, not an independently established real-world fact.
 */
public record EventMention(
        UUID articleId,
        String contentHash,
        EventType type,
        String statement,
        EventModality modality,
        EventTrigger trigger,
        List<EventArgument> arguments,
        MentionedTime time,
        List<EvidenceReference> evidence,
        String rawTypeLabel) {

    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");

    public EventMention {
        Objects.requireNonNull(articleId, "articleId must not be null");
        Objects.requireNonNull(contentHash, "contentHash must not be null");
        if (!SHA_256.matcher(contentHash).matches()) {
            throw new IllegalArgumentException("contentHash must be a lowercase SHA-256 value");
        }
        rawTypeLabel = rawTypeLabel == null && type != null ? type.name() : rawTypeLabel;
        rawTypeLabel = Objects.requireNonNull(rawTypeLabel, "rawTypeLabel must not be null")
                .strip();
        if (rawTypeLabel.isEmpty() || rawTypeLabel.length() > 128) {
            throw new IllegalArgumentException("rawTypeLabel must contain 1..128 characters");
        }
        if (statement == null || statement.isBlank()) {
            throw new IllegalArgumentException("statement must not be blank");
        }
        Objects.requireNonNull(modality, "modality must not be null");
        arguments = List.copyOf(Objects.requireNonNull(arguments, "arguments must not be null"));
        Objects.requireNonNull(time, "time must not be null");
        evidence = List.copyOf(Objects.requireNonNull(evidence, "evidence must not be null"));
        if (evidence.isEmpty()) {
            throw new IllegalArgumentException("evidence must not be empty");
        }
        if (new HashSet<>(evidence).size() != evidence.size()) {
            throw new IllegalArgumentException("evidence must not contain duplicates");
        }

        for (var reference : evidence) {
            requireSameArticle(reference, articleId, contentHash);
        }
        if (trigger != null) {
            requireIncluded(trigger.evidence(), evidence, "trigger");
        }
        for (var argument : arguments) {
            Objects.requireNonNull(argument, "argument must not be null");
            requireIncluded(argument.evidence(), evidence, "argument");
        }
        if (time.evidence() != null) {
            requireIncluded(time.evidence(), evidence, "time");
        }
    }

    public EventMention(
            UUID articleId,
            String contentHash,
            EventType type,
            String statement,
            EventModality modality,
            EventTrigger trigger,
            List<EventArgument> arguments,
            MentionedTime time,
            List<EvidenceReference> evidence) {
        this(
                articleId,
                contentHash,
                type,
                statement,
                modality,
                trigger,
                arguments,
                time,
                evidence,
                type == null ? null : type.name());
    }

    public boolean classified() {
        return type != null;
    }

    private static void requireSameArticle(EvidenceReference reference, UUID articleId, String contentHash) {
        Objects.requireNonNull(reference, "evidence item must not be null");
        if (!articleId.equals(reference.articleId()) || !contentHash.equals(reference.contentHash())) {
            throw new IllegalArgumentException("evidence must reference the mention article snapshot");
        }
    }

    private static void requireIncluded(EvidenceReference reference, List<EvidenceReference> evidence, String field) {
        requireSameArticle(
                Objects.requireNonNull(reference, field + " evidence must not be null"),
                evidence.getFirst().articleId(),
                evidence.getFirst().contentHash());
        if (!evidence.contains(reference)) {
            throw new IllegalArgumentException(field + " evidence must be included in mention evidence");
        }
    }
}
