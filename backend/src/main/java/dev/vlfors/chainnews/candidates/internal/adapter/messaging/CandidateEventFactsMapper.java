package dev.vlfors.chainnews.candidates.internal.adapter.messaging;

import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFacts;

public final class CandidateEventFactsMapper {
    private CandidateEventFactsMapper() {}

    public static CandidateEventFacts map(CanonicalEventFacts wire) {
        return new CandidateEventFacts(
                wire.eventId(),
                wire.eventFactsVersion(),
                wire.membershipVersion(),
                wire.snapshotVersion(),
                wire.eventType() == null
                        ? null
                        : CandidateEventType.valueOf(wire.eventType().name()),
                wire.timeStart(),
                wire.timeEndExclusive(),
                CandidateEventFacts.TimeGranularity.valueOf(
                        wire.timeGranularity().name()),
                CandidateEventFacts.LifecycleStatus.valueOf(
                        wire.lifecycleStatus().name()),
                CandidateEventFacts.ConsistencyStatus.valueOf(
                        wire.consistencyStatus().name()),
                CandidateEventFacts.IdentityStatus.valueOf(wire.identityStatus().name()),
                wire.entities().stream()
                        .map(it -> new CandidateEventFacts.EntityFact(
                                it.entityId(),
                                it.entityPolicyKey(),
                                it.entityKeyVersion(),
                                it.role(),
                                it.provisional(),
                                it.anchorGroupKey()))
                        .toList(),
                CandidateEventFacts.TimeBasis.valueOf(wire.timeBasis().name()),
                wire.temporal(),
                wire.rawTypeLabel(),
                wire.classificationState(),
                wire.classificationVersion());
    }
}
