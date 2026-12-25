package dev.vlfors.chainnews.validation.acceptedrelations;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** PostgreSQL catalogue of mediated paths whose exact step decisions remain published. */
public interface PublishedChainReader {

    List<Chain> list(
            UUID sourceEventId,
            UUID targetEventId,
            UUID participantId,
            ParticipationRole role,
            Position after,
            int maxRows);

    Optional<Chain> find(UUID chainId);

    record Position(Instant firstPublishedAt, UUID chainId) {}

    record Chain(
            UUID chainId, long chainVersion, Instant firstPublishedAt, List<UUID> eventIds, List<Evidence> evidence) {
        public Chain {
            eventIds = List.copyOf(eventIds);
            evidence = List.copyOf(evidence);
        }
    }

    /** Authority must still check the live public source and mention assignment before serving. */
    record Evidence(UUID mentionId, UUID articleId, UUID eventId) {}

    enum ParticipationRole {
        SOURCE,
        INTERMEDIATE,
        TARGET
    }
}
