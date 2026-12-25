package dev.vlfors.chainnews.events.internal.application.resolution.aggregation;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTimeKind;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.TimeGranularity;
import dev.vlfors.chainnews.events.internal.application.resolution.EventTypeResolutionPolicy;
import dev.vlfors.chainnews.events.internal.application.resolution.time.CanonicalTimeInterval;
import dev.vlfors.chainnews.events.internal.application.resolution.time.EventTimeNormalizer;
import dev.vlfors.chainnews.events.internal.application.resolution.time.NormalizedEventTime;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEventVerifier;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.EventConsistencyStatus;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.MentionResolutionFacts;

import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.LOCATION;
import static dev.vlfors.chainnews.events.internal.application.resolution.aggregation.CanonicalConstraintConflict.*;

/** Pure deterministic aggregation of facts from active confirmed mentions. */
public final class CanonicalConstraintAggregator {

    public static final String VERSION = "canonical-constraint-aggregation-v5";
    public static final String CONSTRAINTS_SCHEMA_VERSION = "canonical-event-constraints-v3";

    private final EventTypeResolutionPolicy rolePolicy;

    public CanonicalConstraintAggregator() {
        this(new EventTypeResolutionPolicy());
    }

    CanonicalConstraintAggregator(EventTypeResolutionPolicy rolePolicy) {
        this.rolePolicy = Objects.requireNonNull(rolePolicy);
    }

    public CanonicalConstraintAggregation aggregate(
            EventType canonicalType, Collection<MentionResolutionFacts> sourceFacts, int activeMentionCount) {
        Objects.requireNonNull(sourceFacts, "sourceFacts must not be null");
        if (activeMentionCount < 0) {
            throw new IllegalArgumentException("activeMentionCount must not be negative");
        }
        var facts = List.copyOf(sourceFacts);
        if (facts.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("sourceFacts must not contain null");
        }
        var conflicts = EnumSet.noneOf(CanonicalConstraintConflict.class);
        if (activeMentionCount == 0 || facts.size() != activeMentionCount) {
            conflicts.add(MISSING_SOURCE_FACTS);
        }
        if (facts.stream().anyMatch(fact -> fact.eventType() != canonicalType)) {
            conflicts.add(EVENT_TYPE_MISMATCH);
        }

        var time = aggregateTime(facts, conflicts);
        var identities = aggregateIdentities(facts, conflicts);
        if (canonicalType != null) {
            detectRequiredIdentityConflicts(canonicalType, facts, conflicts);
        }
        return new CanonicalConstraintAggregation(
                VERSION,
                activeMentionCount,
                time,
                identities,
                conflicts.isEmpty() ? EventConsistencyStatus.CONSISTENT : EventConsistencyStatus.INCONSISTENT,
                conflicts);
    }

    private static NormalizedEventTime aggregateTime(
            List<MentionResolutionFacts> facts, Set<CanonicalConstraintConflict> conflicts) {
        var versions = new TreeSet<String>();
        facts.forEach(fact -> versions.add(fact.time().normalizationVersion()));
        var selectedVersion = versions.isEmpty() ? "event-time-normalization-unavailable" : versions.getLast();
        if (versions.stream().anyMatch(version -> !EventTimeNormalizer.comparable(version, selectedVersion))) {
            conflicts.add(TIME_NORMALIZATION_VERSION_MISMATCH);
            return unknownTime(selectedVersion);
        }
        // The restated-cause lookback only reconciles a restatement with an independently dated member; events made
        // of restatements alone keep their own dates, so two restatements with conflicting dates never merge.
        var anchored = facts.stream().anyMatch(fact -> fact.time().interval().isPresent() && !fact.restatedCause());
        var bounded = facts.stream()
                .filter(fact -> fact.time().interval().isPresent())
                .map(fact -> anchored ? comparableTime(fact) : fact.time())
                .toList();
        if (bounded.isEmpty()) {
            return facts.stream()
                    .map(MentionResolutionFacts::time)
                    .min(Comparator.comparing(time -> time.sourceKind().name()
                            + ':'
                            + time.sourceGranularity().name()))
                    .orElseGet(() -> unknownTime(selectedVersion));
        }
        if (bounded.size() == 1) {
            return bounded.getFirst();
        }
        var start = bounded.stream()
                .map(time -> time.interval().orElseThrow().startInclusive())
                .max(Comparator.naturalOrder())
                .orElseThrow();
        var end = bounded.stream()
                .map(time -> time.interval().orElseThrow().endExclusive())
                .min(Comparator.naturalOrder())
                .orElseThrow();
        if (!start.isBefore(end)) {
            conflicts.add(DISJOINT_TIME_INTERVALS);
            return unknownTime(selectedVersion);
        }
        return new NormalizedEventTime(
                EventTimeKind.INTERVAL,
                TimeGranularity.INSTANT,
                Optional.of(new CanonicalTimeInterval(start, end)),
                selectedVersion);
    }

    /**
     * A restated cause usually carries the effect's date; like candidate verification it only bounds the event
     * from above, so its interval is widened backwards by the restated-cause lookback before intersecting.
     */
    private static NormalizedEventTime comparableTime(MentionResolutionFacts fact) {
        var time = fact.time();
        if (!fact.restatedCause()) {
            return time;
        }
        var interval = time.interval().orElseThrow();
        return new NormalizedEventTime(
                EventTimeKind.INTERVAL,
                TimeGranularity.INSTANT,
                Optional.of(new CanonicalTimeInterval(
                        interval.startInclusive().minus(CandidateEventVerifier.RESTATED_CAUSE_LOOKBACK),
                        interval.endExclusive())),
                time.normalizationVersion());
    }

    /** Provisional-only identities of a restated cause are wording drift, not participant evidence. */
    private static boolean restatedProvisionalOnly(MentionResolutionFacts fact, EventArgumentRole role) {
        var ids = fact.identities().participantIds(role);
        return fact.restatedCause() && fact.identities().provisionalEntityIds().containsAll(ids);
    }

    private static ConfirmedIdentityFacts aggregateIdentities(
            List<MentionResolutionFacts> facts, Set<CanonicalConstraintConflict> conflicts) {
        var versions = new TreeSet<String>();
        var participants = new EnumMap<EventArgumentRole, Set<UUID>>(EventArgumentRole.class);
        var locations = new HashSet<UUID>();
        var provisionalIds = new HashSet<UUID>();
        for (var fact : facts) {
            versions.add(fact.identities().resolutionVersion());
            fact.identities()
                    .participantIdsByRole()
                    .forEach((role, ids) -> participants
                            .computeIfAbsent(role, ignored -> new HashSet<>())
                            .addAll(ids));
            locations.addAll(fact.identities().locationIds());
            provisionalIds.addAll(fact.identities().provisionalEntityIds());
        }
        if (versions.stream().anyMatch(version -> !ConfirmedIdentityFacts.comparable(version, versions.getLast()))) {
            conflicts.add(IDENTITY_RESOLUTION_VERSION_MISMATCH);
        }
        var selectedVersion = versions.isEmpty() ? "entity-resolution-unavailable" : versions.getLast();
        return new ConfirmedIdentityFacts(selectedVersion, participants, locations, provisionalIds);
    }

    private void detectRequiredIdentityConflicts(
            EventType canonicalType, List<MentionResolutionFacts> facts, Set<CanonicalConstraintConflict> conflicts) {
        // REL-65: a restated cause was admitted by the verifier (same, related or reworded participant); once the
        // event has an independent member, the restatement's identities do not test the event's consistency.
        var independent = facts.stream().anyMatch(fact -> !fact.restatedCause());
        rolePolicy.requirementFor(canonicalType).ifPresent(requirement -> {
            for (var role : requirement.allOf()) {
                if (role == LOCATION) {
                    var values = facts.stream()
                            .map(fact -> fact.identities().locationIds())
                            .filter(ids -> !ids.isEmpty())
                            .toList();
                    if (hasInsufficientCommonEvidence(values, 1)) {
                        conflicts.add(REQUIRED_LOCATION_CONFLICT);
                    }
                } else {
                    var values = facts.stream()
                            .filter(fact -> !restatedProvisionalOnly(fact, role))
                            .filter(fact -> !independent || !fact.restatedCause())
                            .map(fact -> fact.identities().participantIds(role))
                            .filter(ids -> !ids.isEmpty())
                            .toList();
                    if (hasInsufficientCommonEvidence(values, requirement.minimumDistinctIds(role))) {
                        conflicts.add(REQUIRED_PARTICIPANT_CONFLICT);
                    }
                }
            }
        });
    }

    private static boolean hasInsufficientCommonEvidence(List<Set<UUID>> values, int minimumCommonIds) {
        if (values.size() < 2) {
            return false;
        }
        var intersection = new HashSet<>(values.getFirst());
        for (int index = 1; index < values.size(); index++) {
            intersection.retainAll(values.get(index));
        }
        return intersection.size() < minimumCommonIds;
    }

    private static NormalizedEventTime unknownTime(String version) {
        return new NormalizedEventTime(EventTimeKind.APPROXIMATE, TimeGranularity.UNKNOWN, Optional.empty(), version);
    }
}
