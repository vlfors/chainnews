package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.application.temporal.TemporalRelationAnalyzer;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;
import dev.vlfors.chainnews.causality.internal.domain.EventFacts;
import dev.vlfors.chainnews.causality.internal.domain.EventTime;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceLink;
import dev.vlfors.chainnews.causality.internal.domain.MechanismStep;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceSet;
import dev.vlfors.chainnews.causality.internal.domain.GroupPair;
import dev.vlfors.chainnews.causality.internal.domain.TargetAnalysisGroup;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Builders for causality unit tests; every Event is a DAY-granular OCCURRED event with one evidence item. */
public final class CausalFixtures {
    public static final Instant READY = Instant.parse("2026-10-31T10:00:00Z");

    public static AnalysisSettings settings() {
        return settings(3, 60, 64, 252);
    }

    public static AnalysisSettings settings(int maxTargets, int maxPairs, int maxEvents, int maxEvidence) {
        return new AnalysisSettings(
                "causal-analysis-v2",
                "causal-temporal-v1",
                "causal-evidence-selection-v1",
                "causal-quality-gate-v1",
                "causal-routing-v1",
                4,
                8,
                168,
                6,
                3,
                400,
                maxTargets,
                20,
                maxPairs,
                32,
                maxEvents,
                maxEvidence,
                70_000,
                48_000,
                Duration.ofMillis(500),
                Duration.ofSeconds(5),
                0.8,
                true,
                false,
                true,
                false,
                3,
                2,
                Duration.ofSeconds(10),
                Duration.ofMinutes(10),
                false);
    }

    public static CharacterTokenEstimator estimator() {
        return new CharacterTokenEstimator("test-estimator", 8_000, 0.15, 700);
    }

    public static UUID id(int value) {
        return new UUID(0, value);
    }

    /** Event whose day starts {@code day} days after 2026-01-01. */
    public static EventFacts event(UUID id, int day) {
        var start = Instant.parse("2026-01-01T00:00:00Z").plus(Duration.ofDays(day));
        return new EventFacts(
                id,
                1,
                CausalFingerprint.sha256("facts|" + id),
                "ACQUISITION",
                new EventTime(
                        start, start.plus(Duration.ofDays(1)), EventTime.Granularity.DAY, EventTime.Lifecycle.OCCURRED),
                List.of(new EventFacts.Entity("ab".repeat(32), "BUYER")));
    }

    public static EvidenceItem evidence(UUID eventId, String publisher) {
        var statement = "Statement number " + eventId.getLeastSignificantBits();
        return new EvidenceItem(
                eventId,
                UUID.nameUUIDFromBytes(("m" + eventId + publisher).getBytes()),
                UUID.nameUUIDFromBytes(("a" + eventId + publisher).getBytes()),
                publisher,
                READY,
                "en",
                statement,
                CausalFingerprint.sha256("prov|" + eventId + "|" + publisher),
                null,
                new EvidenceItem.Provenance(
                        CausalFingerprint.sha256("content|" + publisher),
                        0,
                        statement.length(),
                        CausalFingerprint.sha256(statement)));
    }

    public static EventContext found(EventFacts facts, List<EvidenceItem> items) {
        return new EventContext(
                EventContext.Status.FOUND,
                facts,
                new EvidenceSet(1, 1, CausalFingerprint.sha256("set|" + facts.eventId() + items.size()), false, items));
    }

    /** Context for one target at day 100 and the given sources at earlier days. */
    public static Map<EventVersionKey, EventContext> contexts(UUID target, UUID... sources) {
        var result = new HashMap<EventVersionKey, EventContext>();
        result.put(new EventVersionKey(target, 1, 1), found(event(target, 100), List.of(evidence(target, "Reuters"))));
        for (var source : sources) {
            result.put(new EventVersionKey(source, 1, 1), found(event(source, 10), List.of(evidence(source, "AP"))));
        }
        return result;
    }

    public static TargetAnalysisGroup group(UUID target, long generation, UUID... sources) {
        var pairs = new ArrayList<GroupPair>();
        for (int index = 0; index < sources.length; index++) {
            pairs.add(new GroupPair(
                    UUID.nameUUIDFromBytes(("c" + target + sources[index]).getBytes()),
                    1,
                    CausalFingerprint.sha256("eval|" + target + "|" + sources[index]),
                    sources[index],
                    index + 1,
                    1,
                    1,
                    true));
        }
        var runId = UUID.nameUUIDFromBytes(("run" + target + generation).getBytes());
        return new TargetAnalysisGroup(
                null,
                target,
                runId,
                generation,
                CausalFingerprint.sha256("set|" + target + "|" + generation),
                1,
                1,
                pairs,
                runId,
                runId);
    }

    public static ClaimedGroup claimed(TargetAnalysisGroup group, Instant readyAt) {
        var pending = new LinkedHashMap<UUID, ClaimedGroup.PairWork>();
        group.pairs()
                .forEach(pair -> pending.put(
                        pair.candidateId(),
                        new ClaimedGroup.PairWork(
                                pair.candidateId(),
                                hypothesisOf(pair.candidateId()),
                                ModelRoute.STANDARD,
                                0,
                                List.of(),
                                null)));
        return new ClaimedGroup(group, GroupOrigin.ONLINE, readyAt, 0, pending);
    }

    public static UUID hypothesisOf(UUID candidateId) {
        return UUID.nameUUIDFromBytes(("h" + candidateId).getBytes());
    }

    /**
     * Strict v2 assessment: one supported step {@code SOURCE -> TARGET} backed by {@code evidenceRef}
     * and an explicit, moderate causal claim about the relation from the same evidence.
     */
    public static CausalAssessment supported(String evidenceRef) {
        return new CausalAssessment(
                CausalAssessment.RelationType.CONTRIBUTES_TO,
                CausalAssessment.Conclusion.SUPPORTED,
                List.of("MECHANISM_GROUNDED"),
                0.5,
                List.of(new MechanismStep(
                        1,
                        "SOURCE",
                        "TARGET",
                        "change",
                        List.of(evidenceRef),
                        MechanismStep.Support.SUPPORTED,
                        List.of())),
                List.of(
                        new EvidenceLink(
                                evidenceRef,
                                EvidenceLink.Role.EXPLICIT_CAUSAL_CLAIM,
                                EvidenceLink.Position.SUPPORTS,
                                EvidenceLink.TargetKind.RELATION,
                                EvidenceLink.RELATION_REF,
                                EvidenceLink.AssertionMode.EXPLICIT,
                                EvidenceLink.Strength.MODERATE,
                                "states the link"),
                        new EvidenceLink(
                                evidenceRef,
                                EvidenceLink.Role.MECHANISM_STATEMENT,
                                EvidenceLink.Position.SUPPORTS,
                                EvidenceLink.TargetKind.MECHANISM_STEP,
                                "s1",
                                EvidenceLink.AssertionMode.EXPLICIT,
                                EvidenceLink.Strength.MODERATE,
                                "describes the step")),
                List.of(),
                List.of(),
                List.of("NO_COUNTER_EVIDENCE_PROVIDED"),
                List.of(),
                "rationale");
    }

    public static GroupPlanner planner(AnalysisSettings settings) {
        return new GroupPlanner(
                settings,
                new TemporalRelationAnalyzer("causal-temporal-v1"),
                new BatchAssembler(settings, estimator()),
                "llm-causal-batch@test");
    }

    public static PlannedGroup plan(
            AnalysisSettings settings,
            TargetAnalysisGroup group,
            Instant readyAt,
            Map<EventVersionKey, EventContext> contexts) {
        return planner(settings)
                .plan(claimed(group, readyAt), contexts)
                .chunks()
                .getFirst();
    }

    private CausalFixtures() {}
}
