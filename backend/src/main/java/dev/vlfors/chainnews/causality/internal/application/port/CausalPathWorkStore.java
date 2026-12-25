package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathProgress;
import dev.vlfors.chainnews.causality.causalpaths.CausalPathRequest;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.UUID;

/** PostgreSQL queue boundary for planning, independent leg review and finalization. */
public interface CausalPathWorkStore {
    /** Maximum ranked alternatives retained for a path planning job. */
    int MAX_PATH_ALTERNATIVES = 16;

    boolean enqueue(UUID jobId, CausalPathRequest request, Instant now);

    Optional<PlanningClaim> claimPlanning(Instant now, Duration lease);

    void savePlan(PlanningClaim claim, List<PathAlternative> alternatives, Instant now);

    void failPlanning(PlanningClaim claim, String errorCode, Instant availableAt, int maxAttempts);

    Optional<LegClaim> claimLeg(Instant now, Duration lease);

    void completeLeg(LegClaim claim, LegVerdict verdict, Instant now);

    void deferLeg(LegClaim claim, String reason, Instant availableAt);

    void failLeg(LegClaim claim, String errorCode, Instant availableAt, int maxAttempts);

    Optional<FinalizationClaim> claimFinalization(Instant now, Duration lease);

    void complete(FinalizationClaim claim, PathAlternative alternative, UUID pathId, Instant now);

    void completeWithoutPath(FinalizationClaim claim, String reason, Instant now);

    Optional<CausalPathProgress> find(UUID jobId);

    record PlanningClaim(UUID jobId, UUID claimToken, int attemptCount, CausalPathRequest request) {}

    record PathAlternative(int rank, List<UUID> eventIds, List<Leg> legs, String materialFingerprint) {
        public PathAlternative {
            eventIds = List.copyOf(eventIds);
            legs = List.copyOf(legs);
            if (rank <= 0 || eventIds.size() < 3 || eventIds.size() > 5 || legs.size() != eventIds.size() - 1) {
                throw new IllegalArgumentException("invalid path alternative");
            }
            if (new LinkedHashSet<>(eventIds).size() != eventIds.size()) {
                throw new IllegalArgumentException("path alternative repeats a vertex");
            }
            for (int index = 0; index < legs.size(); index++) {
                var leg = legs.get(index);
                if (leg.position() != index + 1
                        || !leg.causeEventId().equals(eventIds.get(index))
                        || !leg.effectEventId().equals(eventIds.get(index + 1))) {
                    throw new IllegalArgumentException("path legs must be ordered and continuous");
                }
            }
        }
    }

    record Leg(int position, UUID causeEventId, UUID effectEventId, UUID candidateId, String materialFingerprint) {
        public Leg {
            if (position <= 0 || causeEventId.equals(effectEventId) || !materialFingerprint.matches("^[0-9a-f]{64}$")) {
                throw new IllegalArgumentException("invalid mechanism leg");
            }
        }
    }

    record LegClaim(String materialFingerprint, UUID claimToken, int attemptCount, Leg leg) {}

    record LegVerdict(UUID reviewId, Outcome outcome, String evidenceLevel, List<String> evidenceIds) {
        public LegVerdict {
            evidenceIds = List.copyOf(evidenceIds);
        }

        public enum Outcome {
            ACCEPTED,
            REJECTED,
            UNRESOLVED
        }
    }

    record FinalizationClaim(
            UUID jobId,
            UUID claimToken,
            long pathVersion,
            CausalPathRequest request,
            List<PathAlternative> alternatives) {}
}
