package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Deterministically groups ranked mention hits into unique Events.
 *
 * <p><strong>Concurrency practice seam:</strong> this class deliberately has
 * no locks or mutable fields. Concurrent workers must pass independently read
 * immutable snapshots. Snapshot consistency is checked through membership
 * versions.</p>
 */
public final class CandidateEventGrouper {

    private static final Comparator<RetrievedMentionCandidate> HIT_ORDER = Comparator.comparingInt(
                    RetrievedMentionCandidate::rank)
            .thenComparing(RetrievedMentionCandidate::similarity, Comparator.reverseOrder())
            .thenComparing(RetrievedMentionCandidate::mentionId);

    private static final Comparator<CandidateEvent> EVENT_ORDER = Comparator.comparingInt(CandidateEvent::minRank)
            .thenComparing(CandidateEvent::maxSimilarity, Comparator.reverseOrder())
            .thenComparing(CandidateEvent::eventId);

    public CandidateEventGroupingResult group(
            Collection<RetrievedMentionCandidate> hits,
            Map<UUID, ActiveAssignmentSnapshot> assignments,
            int eventLimit) {
        Objects.requireNonNull(hits, "hits must not be null");
        Objects.requireNonNull(assignments, "assignments must not be null");
        if (eventLimit <= 0) {
            throw new IllegalArgumentException("eventLimit must be positive");
        }

        var orderedHits = hits.stream()
                .map(hit -> Objects.requireNonNull(hit, "hits must not contain null"))
                .sorted(HIT_ORDER)
                .toList();
        requireUniqueHits(orderedHits);

        var groups = new HashMap<UUID, Accumulator>();
        var unassigned = new ArrayList<RetrievedMentionCandidate>();
        for (var hit : orderedHits) {
            var assignment = assignments.get(hit.mentionId());
            if (assignment == null) {
                unassigned.add(hit);
                continue;
            }
            if (!assignment.mentionId().equals(hit.mentionId())) {
                throw new IllegalArgumentException("assignment map key must match assignment mentionId");
            }
            groups.computeIfAbsent(assignment.eventId(), ignored -> new Accumulator(assignment))
                    .add(hit, assignment);
        }

        var events = groups.values().stream()
                .map(Accumulator::candidate)
                .sorted(EVENT_ORDER)
                .limit(eventLimit)
                .toList();
        return new CandidateEventGroupingResult(events, unassigned);
    }

    private static void requireUniqueHits(List<RetrievedMentionCandidate> hits) {
        var mentionIds = new HashSet<UUID>();
        var ranks = new HashSet<Integer>();
        for (var hit : hits) {
            if (!mentionIds.add(hit.mentionId())) {
                throw new IllegalArgumentException("hits must not contain duplicate mentionId");
            }
            if (!ranks.add(hit.rank())) {
                throw new IllegalArgumentException("hits must not contain duplicate rank");
            }
        }
    }

    private static final class Accumulator {

        private final UUID eventId;
        private final long eventMembershipVersion;
        private final List<SupportingMention> supporting = new ArrayList<>();
        private double maxSimilarity = -1.0;
        private int minRank = Integer.MAX_VALUE;

        private Accumulator(ActiveAssignmentSnapshot assignment) {
            eventId = assignment.eventId();
            eventMembershipVersion = assignment.eventMembershipVersion();
        }

        private void add(RetrievedMentionCandidate hit, ActiveAssignmentSnapshot assignment) {
            if (assignment.eventMembershipVersion() != eventMembershipVersion) {
                throw new InconsistentAssignmentSnapshotException(eventId);
            }
            supporting.add(new SupportingMention(
                    hit.mentionId(),
                    hit.similarity(),
                    hit.rank(),
                    assignment.assignmentId(),
                    assignment.assignmentVersion()));
            maxSimilarity = Math.max(maxSimilarity, hit.similarity());
            minRank = Math.min(minRank, hit.rank());
        }

        private CandidateEvent candidate() {
            return new CandidateEvent(
                    eventId,
                    supporting.stream()
                            .sorted(Comparator.comparingInt(SupportingMention::rank))
                            .toList(),
                    maxSimilarity,
                    minRank,
                    eventMembershipVersion);
        }
    }
}
