package dev.vlfors.chainnews.events.internal.application.resolution.verification;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.port.EntityRelationReader;
import dev.vlfors.chainnews.events.internal.application.resolution.EventTypeResolutionPolicy;
import dev.vlfors.chainnews.events.internal.application.resolution.IdentityRoleRequirement;
import dev.vlfors.chainnews.events.internal.application.resolution.ResolutionCheckResult;
import dev.vlfors.chainnews.events.internal.application.resolution.time.EventTimeNormalizer;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateEvent;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.UnclassifiedEventTypeFamily;
import dev.vlfors.chainnews.events.internal.application.classification.EventLabelNormalizer;

import dev.vlfors.chainnews.events.internal.application.resolution.time.CanonicalTimeInterval;

import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.LOCATION;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LIFECYCLE_COMPATIBLE;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LIFECYCLE_REGRESSION;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LOCATION_CONFLICT;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LOCATION_MATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LOCATION_NOT_REQUIRED;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LOCATION_UNKNOWN;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LOCATION_IDENTITY_RESOLUTION_VERSION_MISMATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LOCATION_UNSUPPORTED_EVENT_TYPE;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_CONFLICT;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_CONTENT_IDENTITY_MATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_PROVISIONAL_EVENT_COMPLETED;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_MATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_RESTATED_CAUSE_PROVISIONAL;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_RESTATED_CAUSE_CONTENT_MATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_NOT_REQUIRED;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_UNKNOWN;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_IDENTITY_RESOLUTION_VERSION_MISMATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_UNSUPPORTED_EVENT_TYPE;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_CONFLICT;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_CONTENT_IDENTITY_MATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_PROVISIONAL_EVENT_COMPLETED;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_NORMALIZATION_VERSION_MISMATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_OVERLAP;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_RESTATED_CAUSE_WINDOW;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_RESTATED_CAUSE_CONTENT_MATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_UNKNOWN;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TYPE_CONFLICT;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TYPE_MATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateSearchRequest.UNCLASSIFIED_SEMANTIC_FALLBACK_MINIMUM_SIMILARITY;

/**
 * Pure hard-conflict verifier for one mention and one canonical Event.
 *
 * <p>This class is deliberately stateless and safe to call in parallel for
 * independent candidates. Parallel orchestration belongs outside this class.</p>
 */
public final class CandidateEventVerifier {

    public static final String VERSION = "candidate-event-verifier-v11";

    /**
     * Content alone may close missing structured dimensions only for an almost
     * identical mention with the exact same open label. Hard conflicts are
     * never replaced by this rule.
     */
    public static final double OPEN_CONTENT_IDENTITY_MINIMUM_SIMILARITY = 0.92;

    /**
     * A source-grounded restatement can close provisional wording and absent-time gaps only when
     * its mapped type, movement direction and semantic content are compatible with the earlier Event.
     */
    public static final double RESTATED_CONTENT_IDENTITY_MINIMUM_SIMILARITY = 0.92;

    /**
     * A restated cause ("X rose because NVIDIA's revenue beat") often carries the effect's date; the cause can be up
     * to this much earlier. The window only extends backwards, so a cause dated after the restatement still conflicts.
     */
    public static final Duration RESTATED_CAUSE_LOOKBACK = Duration.ofDays(7);

    private final EventTypeResolutionPolicy rolePolicy;
    private final EntityRelationReader relations;

    public CandidateEventVerifier() {
        this(EntityRelationReader.NONE);
    }

    /** REL-65: {@code relations} lets a restated cause match a catalog relative of the participant. */
    public CandidateEventVerifier(EntityRelationReader relations) {
        this(new EventTypeResolutionPolicy(), relations);
    }

    CandidateEventVerifier(EventTypeResolutionPolicy rolePolicy) {
        this(rolePolicy, EntityRelationReader.NONE);
    }

    CandidateEventVerifier(EventTypeResolutionPolicy rolePolicy, EntityRelationReader relations) {
        this.rolePolicy = Objects.requireNonNull(rolePolicy, "rolePolicy must not be null");
        this.relations = Objects.requireNonNull(relations, "relations must not be null");
    }

    public CandidateEventEvaluation verify(
            MentionResolutionFacts mention, CandidateEvent retrievedCandidate, CanonicalEventSnapshot candidate) {
        Objects.requireNonNull(mention, "mention must not be null");
        Objects.requireNonNull(retrievedCandidate, "retrievedCandidate must not be null");
        Objects.requireNonNull(candidate, "candidate must not be null");
        if (!retrievedCandidate.eventId().equals(candidate.eventId())) {
            throw new IllegalArgumentException("retrieved candidate and canonical snapshot event IDs differ");
        }
        if (retrievedCandidate.eventMembershipVersion() != candidate.membershipVersion()) {
            throw new StaleCandidateSnapshotException(
                    candidate.eventId(), retrievedCandidate.eventMembershipVersion(), candidate.membershipVersion());
        }

        var typeCheck = checkType(mention, retrievedCandidate, candidate);
        var timeCheck = checkTime(mention, candidate);
        var requirement = mention.eventType() == null
                ? Optional.<IdentityRoleRequirement>empty()
                : rolePolicy.requirementFor(mention.eventType());
        var participantCheck = mention.unresolvedClassification()
                ? checkOpenParticipants(mention, candidate)
                : requirement
                        .map(value -> checkParticipants(mention, candidate, value))
                        .orElseGet(() -> ResolutionCheck.unknown(PARTICIPANT_UNSUPPORTED_EVENT_TYPE));
        var locationCheck = mention.unresolvedClassification()
                ? checkOpenLocations(mention, candidate)
                : requirement
                        .map(value -> checkLocation(mention, candidate, value))
                        .orElseGet(() -> ResolutionCheck.unknown(LOCATION_UNSUPPORTED_EVENT_TYPE));
        var lifecycleCheck = checkLifecycle(mention, candidate);
        var restatedContentIdentity =
                restatedContentIdentityMatches(mention, retrievedCandidate, candidate, typeCheck, lifecycleCheck);
        if (participantCheck.reason() == PARTICIPANT_CONFLICT
                && restatedContentIdentity
                && sameOpenLabel(mention, candidate)
                && onlyProvisionalParticipants(mention.identities())
                && onlyProvisionalParticipants(candidate.identities())) {
            participantCheck = ResolutionCheck.pass(PARTICIPANT_RESTATED_CAUSE_CONTENT_MATCH);
        }
        if (participantCheck.reason() == PARTICIPANT_UNKNOWN
                && restatedContentIdentity
                && hasParticipantAnchor(mention, candidate)) {
            participantCheck = ResolutionCheck.pass(PARTICIPANT_RESTATED_CAUSE_CONTENT_MATCH);
        }
        var relatedDirectionalRestatement =
                participantCheck.reason() == ResolutionReasonCode.PARTICIPANT_RESTATED_CAUSE_RELATED
                        && sameKnownMovementDirection(mention.rawTypeLabel(), candidate.rawTypeLabel())
                        && retrievedCandidate.maxSimilarity() >= RESTATED_CONTENT_IDENTITY_MINIMUM_SIMILARITY;
        if (timeCheck.reason() == TIME_UNKNOWN
                && (restatedContentIdentity || relatedDirectionalRestatement)
                && participantCheck.result() == ResolutionCheckResult.PASS) {
            timeCheck = ResolutionCheck.pass(TIME_RESTATED_CAUSE_CONTENT_MATCH);
        }
        if (contentIdentityMatches(mention, retrievedCandidate, candidate, typeCheck)) {
            if (timeCheck.reason() == TIME_UNKNOWN) {
                timeCheck = ResolutionCheck.pass(TIME_CONTENT_IDENTITY_MATCH);
            }
            if (participantCheck.reason() == PARTICIPANT_UNKNOWN) {
                participantCheck = ResolutionCheck.pass(PARTICIPANT_CONTENT_IDENTITY_MATCH);
            }
        }
        var completesProvisionalEvent =
                completesProvisionalEvent(mention, retrievedCandidate, candidate, typeCheck, lifecycleCheck);
        if (completesProvisionalEvent && participantCheck.reason() == PARTICIPANT_UNKNOWN) {
            participantCheck = ResolutionCheck.pass(PARTICIPANT_PROVISIONAL_EVENT_COMPLETED);
        }
        if (completesProvisionalEvent
                && timeCheck.reason() == TIME_UNKNOWN
                && participantCheck.result() == ResolutionCheckResult.PASS) {
            timeCheck = ResolutionCheck.pass(TIME_PROVISIONAL_EVENT_COMPLETED);
        }

        return new CandidateEventEvaluation(
                candidate.eventId(),
                candidate.membershipVersion(),
                typeCheck,
                timeCheck,
                participantCheck,
                locationCheck,
                lifecycleCheck,
                aggregateStatus(candidate, typeCheck, timeCheck, participantCheck, locationCheck, lifecycleCheck));
    }

    private static boolean contentIdentityMatches(
            MentionResolutionFacts mention,
            CandidateEvent retrievedCandidate,
            CanonicalEventSnapshot candidate,
            ResolutionCheck typeCheck) {
        var sameOpenLabel = Objects.equals(
                EventLabelNormalizer.normalize(mention.rawTypeLabel()),
                EventLabelNormalizer.normalize(candidate.rawTypeLabel()));
        var anchoredSemanticParaphrase = hasIdentityAnchor(mention, candidate)
                && retrievedCandidate.maxSimilarity() >= UNCLASSIFIED_SEMANTIC_FALLBACK_MINIMUM_SIMILARITY
                && !knownMovementDirectionConflict(mention.rawTypeLabel(), candidate.rawTypeLabel());
        return mention.unresolvedClassification()
                && mention.contentGrounded()
                && typeCheck.result() == ResolutionCheckResult.PASS
                && (sameOpenLabel || anchoredSemanticParaphrase)
                && retrievedCandidate.maxSimilarity() >= OPEN_CONTENT_IDENTITY_MINIMUM_SIMILARITY;
    }

    private static boolean restatedContentIdentityMatches(
            MentionResolutionFacts mention,
            CandidateEvent retrievedCandidate,
            CanonicalEventSnapshot candidate,
            ResolutionCheck typeCheck,
            ResolutionCheck lifecycleCheck) {
        return mention.restatedCause()
                && mention.contentGrounded()
                && mention.eventType() != null
                && typeCheck.result() == ResolutionCheckResult.PASS
                && lifecycleCheck.result() == ResolutionCheckResult.PASS
                && !knownMovementDirectionConflict(mention.rawTypeLabel(), candidate.rawTypeLabel())
                && retrievedCandidate.maxSimilarity() >= RESTATED_CONTENT_IDENTITY_MINIMUM_SIMILARITY;
    }

    /**
     * A complete, grounded mention may enrich one earlier provisional Event created from an elliptical
     * causal endpoint. This is intentionally narrower than ordinary semantic matching: the mapped type,
     * raw label, lifecycle and a participant identity must already agree, while the candidate alone is
     * missing a required role. Multiple such candidates remain ambiguous in the decision policy.
     */
    private boolean completesProvisionalEvent(
            MentionResolutionFacts mention,
            CandidateEvent retrievedCandidate,
            CanonicalEventSnapshot candidate,
            ResolutionCheck typeCheck,
            ResolutionCheck lifecycleCheck) {
        return mention.eventType() != null
                && rolePolicy.hasRequiredIdentities(mention.eventType(), mention.identities())
                && !rolePolicy.hasRequiredIdentities(candidate.eventType(), candidate.identities())
                && typeCheck.result() == ResolutionCheckResult.PASS
                && lifecycleCheck.result() == ResolutionCheckResult.PASS
                && sameOpenLabel(mention, candidate)
                && hasParticipantAnchor(mention, candidate)
                && retrievedCandidate.maxSimilarity() >= RESTATED_CONTENT_IDENTITY_MINIMUM_SIMILARITY;
    }

    private static boolean sameOpenLabel(MentionResolutionFacts mention, CanonicalEventSnapshot candidate) {
        return Objects.equals(
                EventLabelNormalizer.normalize(mention.rawTypeLabel()),
                EventLabelNormalizer.normalize(candidate.rawTypeLabel()));
    }

    private static boolean hasParticipantAnchor(MentionResolutionFacts mention, CanonicalEventSnapshot candidate) {
        var mentionIds = new HashSet<UUID>();
        mention.identities().participantIdsByRole().values().forEach(mentionIds::addAll);
        var candidateIds = new HashSet<UUID>();
        candidate.identities().participantIdsByRole().values().forEach(candidateIds::addAll);
        return intersects(mentionIds, candidateIds);
    }

    private static boolean hasIdentityAnchor(MentionResolutionFacts mention, CanonicalEventSnapshot candidate) {
        return hasParticipantAnchor(mention, candidate)
                || intersects(
                        mention.identities().locationIds(),
                        candidate.identities().locationIds());
    }

    /** Direction is a hard semantic guard for broad MARKET_MOVEMENT types. */
    private static boolean sameKnownMovementDirection(String left, String right) {
        var first = movementDirection(left);
        return first != MovementDirection.UNKNOWN && first == movementDirection(right);
    }

    private static boolean knownMovementDirectionConflict(String left, String right) {
        var first = movementDirection(left);
        var second = movementDirection(right);
        return first != MovementDirection.UNKNOWN && second != MovementDirection.UNKNOWN && first != second;
    }

    private static MovementDirection movementDirection(String value) {
        var normalized = EventLabelNormalizer.normalize(value);
        if (normalized == null) return MovementDirection.UNKNOWN;
        var tokens =
                new HashSet<>(Arrays.asList(normalized.toLowerCase(Locale.ROOT).split("_")));
        if (!Collections.disjoint(
                tokens,
                Set.of(
                        "rise",
                        "rises",
                        "rose",
                        "rising",
                        "increase",
                        "increased",
                        "increases",
                        "jump",
                        "jumped",
                        "jumps",
                        "gain",
                        "gained",
                        "gains",
                        "climb",
                        "climbed",
                        "climbs",
                        "surge",
                        "surged",
                        "surges",
                        "up"))) {
            return MovementDirection.UP;
        }
        if (!Collections.disjoint(
                tokens,
                Set.of(
                        "fall",
                        "falls",
                        "fell",
                        "falling",
                        "decrease",
                        "decreased",
                        "decreases",
                        "drop",
                        "dropped",
                        "drops",
                        "decline",
                        "declined",
                        "declines",
                        "slip",
                        "slipped",
                        "slips",
                        "loss",
                        "losses",
                        "down"))) {
            return MovementDirection.DOWN;
        }
        return MovementDirection.UNKNOWN;
    }

    private enum MovementDirection {
        UP,
        DOWN,
        UNKNOWN
    }

    private static ResolutionCheck checkType(
            MentionResolutionFacts mention, CandidateEvent retrievedCandidate, CanonicalEventSnapshot candidate) {
        if (mention.eventType() != null) {
            return mention.eventType() == candidate.eventType()
                    ? ResolutionCheck.pass(TYPE_MATCH)
                    : ResolutionCheck.fail(TYPE_CONFLICT);
        }
        if (candidate.eventType() != null) return ResolutionCheck.fail(TYPE_CONFLICT);
        if (Objects.equals(
                EventLabelNormalizer.normalize(mention.rawTypeLabel()),
                EventLabelNormalizer.normalize(candidate.rawTypeLabel()))) {
            return ResolutionCheck.pass(TYPE_MATCH);
        }
        if (!"UNCLASSIFIED".equals(mention.classificationState())
                || !"UNCLASSIFIED".equals(candidate.classificationState())) {
            return ResolutionCheck.fail(TYPE_CONFLICT);
        }
        var mentionFamily = UnclassifiedEventTypeFamily.fromRawLabel(mention.rawTypeLabel());
        var candidateFamily = UnclassifiedEventTypeFamily.fromRawLabel(candidate.rawTypeLabel());
        var sameFamily = mentionFamily.isPresent() && mentionFamily.equals(candidateFamily);
        var semanticParaphrase = retrievedCandidate.maxSimilarity() >= UNCLASSIFIED_SEMANTIC_FALLBACK_MINIMUM_SIMILARITY
                && hasIdentityAnchor(mention, candidate)
                && !knownMovementDirectionConflict(mention.rawTypeLabel(), candidate.rawTypeLabel());
        return sameFamily || semanticParaphrase
                ? ResolutionCheck.pass(TYPE_MATCH)
                : ResolutionCheck.fail(TYPE_CONFLICT);
    }

    private static ResolutionCheck checkOpenParticipants(
            MentionResolutionFacts mention, CanonicalEventSnapshot candidate) {
        if (!sameIdentityVersion(mention, candidate)) {
            return ResolutionCheck.unknown(PARTICIPANT_IDENTITY_RESOLUTION_VERSION_MISMATCH);
        }
        var mentionIds = new HashSet<UUID>();
        mention.identities().participantIdsByRole().values().forEach(mentionIds::addAll);
        var candidateIds = new HashSet<UUID>();
        candidate.identities().participantIdsByRole().values().forEach(candidateIds::addAll);
        if (mentionIds.isEmpty() || candidateIds.isEmpty()) return ResolutionCheck.unknown(PARTICIPANT_UNKNOWN);
        return intersects(mentionIds, candidateIds)
                ? ResolutionCheck.pass(PARTICIPANT_MATCH)
                : ResolutionCheck.fail(PARTICIPANT_CONFLICT);
    }

    private static ResolutionCheck checkOpenLocations(
            MentionResolutionFacts mention, CanonicalEventSnapshot candidate) {
        var mentionIds = mention.identities().locationIds();
        var candidateIds = candidate.identities().locationIds();
        if (mentionIds.isEmpty() || candidateIds.isEmpty()) return ResolutionCheck.pass(LOCATION_NOT_REQUIRED);
        return intersects(mentionIds, candidateIds)
                ? ResolutionCheck.pass(LOCATION_MATCH)
                : ResolutionCheck.fail(LOCATION_CONFLICT);
    }

    private static ResolutionCheck checkTime(MentionResolutionFacts mention, CanonicalEventSnapshot candidate) {
        var mentionTime = mention.time();
        var candidateTime = candidate.time();
        if (!EventTimeNormalizer.comparable(mentionTime.normalizationVersion(), candidateTime.normalizationVersion())) {
            return ResolutionCheck.unknown(TIME_NORMALIZATION_VERSION_MISMATCH);
        }
        if (mentionTime.interval().isEmpty() || candidateTime.interval().isEmpty()) {
            return ResolutionCheck.unknown(TIME_UNKNOWN);
        }
        var mentionInterval = mentionTime.interval().orElseThrow();
        var candidateInterval = candidateTime.interval().orElseThrow();
        if (mentionInterval.overlaps(candidateInterval)) {
            return ResolutionCheck.pass(TIME_OVERLAP);
        }
        if (mention.restatedCause()
                && new CanonicalTimeInterval(
                                mentionInterval.startInclusive().minus(RESTATED_CAUSE_LOOKBACK),
                                mentionInterval.endExclusive())
                        .overlaps(candidateInterval)) {
            return ResolutionCheck.pass(TIME_RESTATED_CAUSE_WINDOW);
        }
        return ResolutionCheck.fail(TIME_CONFLICT);
    }

    private ResolutionCheck checkParticipants(
            MentionResolutionFacts mention, CanonicalEventSnapshot candidate, IdentityRoleRequirement requirement) {
        var allOf =
                requirement.allOf().stream().filter(role -> role != LOCATION).toList();
        var anyOf = requirement.anyOf().stream().toList();
        if (allOf.isEmpty() && anyOf.isEmpty()) {
            return ResolutionCheck.pass(PARTICIPANT_NOT_REQUIRED);
        }
        if (!sameIdentityVersion(mention, candidate)) {
            return ResolutionCheck.unknown(PARTICIPANT_IDENTITY_RESOLUTION_VERSION_MISMATCH);
        }

        var hasUnknown = false;
        var provisionalOnly = false;
        // REL-52 G1: some role must actually be shared before provisional wording drift is tolerated.
        var anchored = false;
        var related = false;
        for (var role : allOf) {
            var comparison = compareRole(mention, candidate, role, requirement.minimumDistinctIds(role));
            if (comparison == ResolutionCheckResult.FAIL && restatedRelated(mention, candidate, role)) {
                related = true;
                anchored = true;
                continue;
            }
            if (comparison == ResolutionCheckResult.FAIL) {
                if (!restatedProvisionalMismatch(mention, candidate, role)) {
                    return ResolutionCheck.fail(PARTICIPANT_CONFLICT);
                }
                provisionalOnly = true;
                continue;
            }
            anchored |= comparison == ResolutionCheckResult.PASS;
            hasUnknown |= comparison == ResolutionCheckResult.UNKNOWN;
        }

        if (!anyOf.isEmpty()) {
            var anyMatch = false;
            var anyUnknown = false;
            var anyProvisionalOnly = false;
            for (var role : anyOf) {
                var comparison = compareIdentityRole(mention, candidate, role, 1);
                var relative = comparison == ResolutionCheckResult.FAIL && restatedRelated(mention, candidate, role);
                related |= relative;
                anyMatch |= comparison == ResolutionCheckResult.PASS || relative;
                anyUnknown |= comparison == ResolutionCheckResult.UNKNOWN;
                anyProvisionalOnly |= comparison == ResolutionCheckResult.FAIL
                        && restatedProvisionalMismatch(mention, candidate, role);
            }
            if (!anyMatch && !anyUnknown) {
                if (!anyProvisionalOnly) {
                    return ResolutionCheck.fail(PARTICIPANT_CONFLICT);
                }
                provisionalOnly = true;
            } else {
                anchored |= anyMatch;
                hasUnknown |= !anyMatch;
            }
        }

        if (hasUnknown) {
            return ResolutionCheck.unknown(PARTICIPANT_UNKNOWN);
        }
        // Different provisional participants with nothing else in common are different events
        // («Spot XRP ETFs» vs «U.S. spot Ethereum ETFs»), not a restatement in other words.
        if (provisionalOnly && !anchored) {
            return ResolutionCheck.fail(PARTICIPANT_CONFLICT);
        }
        if (provisionalOnly) return ResolutionCheck.pass(PARTICIPANT_RESTATED_CAUSE_PROVISIONAL);
        return related
                ? ResolutionCheck.pass(ResolutionReasonCode.PARTICIPANT_RESTATED_CAUSE_RELATED)
                : ResolutionCheck.pass(PARTICIPANT_MATCH);
    }

    /**
     * REL-65: for a restated cause only, a role whose ids differ but belong to one catalog asset family
     * («oil prices» = crude oil, the Event's Brent crude) is the same participant restated more loosely.
     */
    private boolean restatedRelated(
            MentionResolutionFacts mention, CanonicalEventSnapshot candidate, EventArgumentRole role) {
        if (!mention.restatedCause() || role == LOCATION) return false;
        var mentionIds = mention.identities().participantIds(role);
        var candidateIds = candidate.identities().participantIds(role);
        return !mentionIds.isEmpty() && !candidateIds.isEmpty() && relations.related(mentionIds, candidateIds);
    }

    /**
     * For a restated cause only: a role mismatch where one side names the participant only with provisional
     * (unconfirmed, free-text) identities is wording drift ("its Texas mining facility" vs "bitcoin mining facility
     * in Texas"), not evidence of a different event — provided another role is shared (REL-52 G1). A mismatch
     * between confirmed identities stays a conflict.
     */
    private static boolean restatedProvisionalMismatch(
            MentionResolutionFacts mention, CanonicalEventSnapshot candidate, EventArgumentRole role) {
        if (!mention.restatedCause() || role == LOCATION) {
            return false;
        }
        return onlyProvisional(mention.identities(), role) || onlyProvisional(candidate.identities(), role);
    }

    private static boolean onlyProvisional(ConfirmedIdentityFacts identities, EventArgumentRole role) {
        var ids = identities.participantIds(role);
        return !ids.isEmpty() && identities.provisionalEntityIds().containsAll(ids);
    }

    private static boolean onlyProvisionalParticipants(ConfirmedIdentityFacts identities) {
        var ids = new HashSet<UUID>();
        identities.participantIdsByRole().values().forEach(ids::addAll);
        return !ids.isEmpty() && identities.provisionalEntityIds().containsAll(ids);
    }

    private static ResolutionCheckResult compareRole(
            MentionResolutionFacts mention,
            CanonicalEventSnapshot candidate,
            EventArgumentRole role,
            int minimumCommonIds) {
        return compareIds(
                mention.identities().participantIds(role),
                candidate.identities().participantIds(role),
                minimumCommonIds);
    }

    private static ResolutionCheckResult compareIdentityRole(
            MentionResolutionFacts mention,
            CanonicalEventSnapshot candidate,
            EventArgumentRole role,
            int minimumCommonIds) {
        if (role != LOCATION) {
            return compareRole(mention, candidate, role, minimumCommonIds);
        }
        return compareIds(
                mention.identities().locationIds(), candidate.identities().locationIds(), minimumCommonIds);
    }

    private static ResolutionCheckResult compareIds(
            Set<UUID> mentionIds, Set<UUID> candidateIds, int minimumCommonIds) {
        if (mentionIds.size() < minimumCommonIds || candidateIds.size() < minimumCommonIds) {
            return ResolutionCheckResult.UNKNOWN;
        }
        return intersectionSize(mentionIds, candidateIds) >= minimumCommonIds
                ? ResolutionCheckResult.PASS
                : ResolutionCheckResult.FAIL;
    }

    private static ResolutionCheck checkLocation(
            MentionResolutionFacts mention, CanonicalEventSnapshot candidate, IdentityRoleRequirement requirement) {
        if (!requirement.allOf().contains(LOCATION)) {
            return ResolutionCheck.pass(LOCATION_NOT_REQUIRED);
        }
        if (!sameIdentityVersion(mention, candidate)) {
            return ResolutionCheck.unknown(LOCATION_IDENTITY_RESOLUTION_VERSION_MISMATCH);
        }
        var mentionIds = mention.identities().locationIds();
        var candidateIds = candidate.identities().locationIds();
        if (mentionIds.isEmpty() || candidateIds.isEmpty()) {
            return ResolutionCheck.unknown(LOCATION_UNKNOWN);
        }
        return intersects(mentionIds, candidateIds)
                ? ResolutionCheck.pass(LOCATION_MATCH)
                : ResolutionCheck.fail(LOCATION_CONFLICT);
    }

    /**
     * A mention may confirm or advance a candidate's lifecycle but never
     * attach to an Event that is already further along: a planned mention
     * cannot join an Event that has started or occurred.
     */
    private static ResolutionCheck checkLifecycle(MentionResolutionFacts mention, CanonicalEventSnapshot candidate) {
        return mention.lifecycle().compareTo(candidate.lifecycle()) >= 0
                ? ResolutionCheck.pass(LIFECYCLE_COMPATIBLE)
                : ResolutionCheck.fail(LIFECYCLE_REGRESSION);
    }

    private static boolean sameIdentityVersion(MentionResolutionFacts mention, CanonicalEventSnapshot candidate) {
        return ConfirmedIdentityFacts.comparable(
                mention.identities().resolutionVersion(), candidate.identities().resolutionVersion());
    }

    private static boolean intersects(Set<UUID> first, Set<UUID> second) {
        return intersectionSize(first, second) > 0;
    }

    private static long intersectionSize(Set<UUID> first, Set<UUID> second) {
        var smaller = first.size() <= second.size() ? first : second;
        var larger = smaller == first ? second : first;
        return smaller.stream().filter(larger::contains).count();
    }

    private static CandidateEvaluationStatus aggregateStatus(
            CanonicalEventSnapshot candidate, ResolutionCheck... checks) {
        if (candidate.consistencyStatus() == EventConsistencyStatus.INCONSISTENT) {
            return CandidateEvaluationStatus.INCONSISTENT;
        }
        for (var check : checks) {
            if (check.result() == ResolutionCheckResult.FAIL) {
                return CandidateEvaluationStatus.REJECTED;
            }
        }
        for (var check : checks) {
            if (check.result() == ResolutionCheckResult.UNKNOWN) {
                return CandidateEvaluationStatus.UNKNOWN;
            }
        }
        return CandidateEvaluationStatus.ADMISSIBLE;
    }
}
