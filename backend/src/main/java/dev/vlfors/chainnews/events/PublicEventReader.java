package dev.vlfors.chainnews.events;

import org.springframework.modulith.NamedInterface;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Authoritative public event and evidence views owned by the events module. */
@NamedInterface("query-views")
public interface PublicEventReader {

    boolean validSearchTerms(String query);

    List<Event> search(Search search, Position after, int maxRows);

    Set<UUID> visibleEvents(Set<UUID> ids);

    Set<Evidence> publicEvidence(Set<Evidence> refs);

    record Search(String query, String type, String lifecycleStatus, UUID entityId, Instant from, Instant to) {}

    record Position(Instant createdAt, UUID eventId) {}

    record Event(
            UUID eventId,
            String type,
            String lifecycleStatus,
            EventTime occurredAt,
            String displayLabel,
            List<Entity> primaryEntities,
            Instant createdAt) {}

    record EventTime(Instant from, Instant to, String precision) {}

    record Entity(UUID entityId, String displayName) {}

    /** A null eventId permits any current public assignment of the exact mention and article. */
    record Evidence(UUID mentionId, UUID articleId, UUID eventId) {}
}
