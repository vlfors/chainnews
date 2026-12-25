package dev.vlfors.chainnews.events.internal.application.resolution;

import dev.vlfors.chainnews.events.internal.application.port.ConfirmedIdentityFactsProvider;
import dev.vlfors.chainnews.events.internal.application.port.EventRelationClaimLinkRefresher;
import dev.vlfors.chainnews.events.internal.application.port.ProvisionalEventReader;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;

/**
 * REL-66 — simplified incremental Event reconciliation. «No candidates» at resolution time is a search result,
 * not a decision that the event is new: when a mention has been resolved, the provisional single-mention Events
 * around it (created earlier because nothing matched then, including a first grounded unknown classification)
 * are re-resolved against the Events that exist now. Each member moves only when the ordinary verification
 * (with the member as the source) admits another
 * Event; an emptied Event becomes inconsistent (MISSING_SOURCE_FACTS) and leaves candidate search by the existing
 * path. Provisional Events are those whose founding decision was CREATE_NEW for lack of a match, capped at
 * {@link #MAX_MEMBERS} members to bound the cost.
 *
 * <p>Runs after the triggering resolution has committed, so two articles processed in parallel see each
 * other. Emptied Events have no members and cannot attract mentions back, so moves do not ping-pong.</p>
 */
public final class ReconcileProvisionalEvents {
    public static final String VERSION = "event-reconciliation-v3";
    static final int MAX_MEMBERS = 5;

    private final ResolveEventMention resolver;
    private final ProvisionalEventReader provisional;
    private final ConfirmedIdentityFactsProvider identities;
    private final EventRelationClaimLinkRefresher relationLinks;

    public ReconcileProvisionalEvents(
            ResolveEventMention resolver,
            ProvisionalEventReader provisional,
            ConfirmedIdentityFactsProvider identities) {
        this(resolver, provisional, identities, EventRelationClaimLinkRefresher.NONE);
    }

    public ReconcileProvisionalEvents(
            ResolveEventMention resolver,
            ProvisionalEventReader provisional,
            ConfirmedIdentityFactsProvider identities,
            EventRelationClaimLinkRefresher relationLinks) {
        this.resolver = Objects.requireNonNull(resolver, "resolver must not be null");
        this.provisional = Objects.requireNonNull(provisional, "provisional must not be null");
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
        this.relationLinks = Objects.requireNonNull(relationLinks, "relationLinks must not be null");
    }

    /** @return how many provisional mentions moved into another Event */
    public int afterResolution(UUID mentionId, String processingVersion, UUID correlationId) {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        var neighbours = resolver.neighbourState(mentionId);
        var own = provisional.activeEventOf(mentionId);
        if (own.isEmpty()) {
            var retryVersion = unresolvedReconciliationVersion(processingVersion, neighbours.fingerprint());
            var command = new ResolveEventMentionCommand(
                    mentionId,
                    retryVersion,
                    identities.findForMention(mentionId),
                    false,
                    correlationId,
                    UUID.nameUUIDFromBytes(("reconcile-unresolved:" + mentionId + ":" + retryVersion)
                            .getBytes(StandardCharsets.UTF_8)));
            resolver.execute(command);
            own = provisional.activeEventOf(mentionId);
        }
        if (own.isEmpty()) return 0;
        var touched = new TreeSet<UUID>();
        touched.add(own.orElseThrow());
        var moved = 0;
        for (var neighbour : neighbours.eventIds()) {
            if (neighbour.equals(own.get())) continue;
            touched.add(neighbour);
            for (var member : provisional.provisionalMembers(neighbour, MAX_MEMBERS)) {
                if (member.equals(mentionId)) continue;
                var command = new ResolveEventMentionCommand(
                        member,
                        reconciliationVersion(processingVersion, neighbour, own.get()),
                        identities.findForMention(member),
                        false,
                        correlationId,
                        UUID.nameUUIDFromBytes(
                                ("reconcile:" + mentionId + ":" + member).getBytes(StandardCharsets.UTF_8)));
                if (resolver.reconcile(command, neighbour)
                        .flatMap(result -> result.resolvedEventId())
                        .filter(target -> !target.equals(neighbour))
                        .isPresent()) {
                    moved++;
                    provisional.activeEventOf(member).ifPresent(touched::add);
                }
            }
        }
        // A concurrent cause/effect assignment may have committed after an earlier derivation query. The
        // fingerprinted refresh is level-triggered: it repairs a missed link and is a no-op when state is current.
        relationLinks.refresh(touched, correlationId, correlationId);
        return moved;
    }

    /** One decision per (mention's Event, triggering Event, processing version): a redelivery replays it. */
    static String reconciliationVersion(String processingVersion, UUID fromEvent, UUID triggerEvent) {
        return "reconcile-v2-"
                + UUID.nameUUIDFromBytes(
                        (processingVersion + "|" + fromEvent + "|" + triggerEvent).getBytes(StandardCharsets.UTF_8));
    }

    static String unresolvedReconciliationVersion(String processingVersion, String neighbourFingerprint) {
        return "reconcile-unresolved-v1-"
                + UUID.nameUUIDFromBytes(
                        (processingVersion + "|" + neighbourFingerprint).getBytes(StandardCharsets.UTF_8));
    }
}
