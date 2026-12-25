package dev.vlfors.chainnews.ingestion.internal.application;

import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Component
public final class ArticleIdentityResolver {

    public Optional<Resolution> resolve(List<Match> matches) {
        Objects.requireNonNull(matches, "matches must not be null");
        if (matches.isEmpty()) {
            return Optional.empty();
        }

        var ordered = matches.stream()
                .sorted(Comparator.comparingInt(match -> match.kind().priority()))
                .toList();
        var selected = ordered.getFirst();
        var conflicting = ordered.stream()
                .filter(match -> !match.articleId().equals(selected.articleId()))
                .toList();
        if (!conflicting.isEmpty()) {
            throw new ArticleIdentityConflictException(
                    "Article identities disagree: selected=" + selected + ", conflicting=" + conflicting);
        }
        return Optional.of(new Resolution(selected.articleId(), selected.kind()));
    }

    public enum Kind {
        VERIFIED_CANONICAL(0),
        PROVIDER_EXTERNAL_ID(1),
        FINAL_URL(2),
        PROVIDER_URL(3);

        private final int priority;

        Kind(int priority) {
            this.priority = priority;
        }

        int priority() {
            return priority;
        }
    }

    public record Match(Kind kind, String value, UUID articleId) {

        public Match {
            Objects.requireNonNull(kind, "kind must not be null");
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("value must not be blank");
            }
            value = value.strip();
            Objects.requireNonNull(articleId, "articleId must not be null");
        }
    }

    public record Resolution(UUID articleId, Kind matchedBy) {

        public Resolution {
            Objects.requireNonNull(articleId, "articleId must not be null");
            Objects.requireNonNull(matchedBy, "matchedBy must not be null");
        }
    }
}
