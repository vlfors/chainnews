package dev.vlfors.chainnews.candidates.internal.application.generation;

import dev.vlfors.chainnews.candidates.internal.application.port.ImpactSignatureGenerator;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts.EntityFact;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import dev.vlfors.chainnews.candidates.internal.domain.CausalSignature;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class ImpactSignaturePipelineTest {
    @Test
    void aSignatureFailureRetriesThenStopsAndASuccessIsNotGeneratedAgain() {
        assertThat(ImpactSignatureJobs.failure(1)).isEqualTo("RETRY");
        assertThat(ImpactSignatureJobs.failure(ImpactSignatureJobs.MAX_ATTEMPTS))
                .isEqualTo("FAILED");
        assertThat(ImpactSignatureJobs.decide("same", "SUCCESS", "same")).isEqualTo(ImpactSignatureJobs.Decision.SKIP);
        assertThat(ImpactSignatureJobs.decide("same", "FAILED", "same")).isEqualTo(ImpactSignatureJobs.Decision.RUN);
    }

    @Test
    void changedFactsProduceBothSignaturesAndAnImpactCandidateWithoutASharedEntity() {
        var law = facts(CandidateEventType.LAW_POLICY_CHANGE, "semiconductor");
        var miners = facts(CandidateEventType.MARKET_MOVEMENT, "semiconductor");
        var wheat = facts(CandidateEventType.MARKET_MOVEMENT, "grain");
        var calls = new AtomicInteger();
        ImpactSignatureGenerator generator = (event, role) -> {
            calls.incrementAndGet();
            return ImpactSignaturePlanner.plan(event, role, ImpactOntology.classes(event, role));
        };
        var lawImpact = ImpactSignatureRefresh.decide(law, CausalSignature.Role.IMPACT, null, null, generator, 0)
                .orElseThrow()
                .signature();
        var lawExposure = ImpactSignatureRefresh.decide(law, CausalSignature.Role.EXPOSURE, null, null, generator, 0)
                .orElseThrow()
                .signature();
        var minerExposure = ImpactSignatureRefresh.decide(
                        miners, CausalSignature.Role.EXPOSURE, null, null, generator, 0)
                .orElseThrow()
                .signature();
        var wheatImpact = ImpactSignatureRefresh.decide(wheat, CausalSignature.Role.IMPACT, null, null, generator, 0)
                .orElseThrow()
                .signature();
        assertThat(calls).hasValue(4);
        var storedJob = ImpactOntology.jobFingerprint(law.fingerprint().value());
        assertThat(storedJob).isNotEqualTo(law.fingerprint().value());
        assertThat(ImpactSignatureJobs.decide(law.fingerprint().value(), "DONE", storedJob))
                .isEqualTo(ImpactSignatureJobs.Decision.RUN);
        assertThat(ImpactSignatureRefresh.decide(law, CausalSignature.Role.IMPACT, storedJob, "DONE", generator, 0))
                .isEmpty();
        assertThat(calls).hasValue(4);

        var changed = new CandidateEventFacts(
                law.eventId(),
                2,
                1,
                1,
                CandidateEventType.LAW_POLICY_CHANGE,
                null,
                null,
                CandidateEventFacts.TimeGranularity.UNKNOWN,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of(new EntityFact(UUID.randomUUID(), "policy", 1, "SUBJECT", false)));
        ImpactSignatureRefresh.decide(changed, CausalSignature.Role.IMPACT, storedJob, "DONE", generator, 0)
                .orElseThrow();
        assertThat(calls).hasValue(5);
        assertThat(ImpactSignatureRefresh.affected(minerExposure, List.of())).containsExactly(miners.eventId());
        assertThat(ImpactSignatureRefresh.affected(lawImpact, List.of(miners.eventId())))
                .containsExactly(miners.eventId());

        var selected = ImpactExposureSources.select(
                miners,
                minerExposure,
                List.of(
                        new ImpactExposureSources.Candidate(law, lawImpact),
                        new ImpactExposureSources.Candidate(wheat, wheatImpact),
                        new ImpactExposureSources.Candidate(miners, lawImpact)),
                Set.of(),
                1);
        assertThat(selected.only())
                .singleElement()
                .extracting(pair -> pair.source().eventId())
                .isEqualTo(law.eventId());
        assertThat(law.entities())
                .extracting(EntityFact::entityId)
                .doesNotContainAnyElementsOf(
                        miners.entities().stream().map(EntityFact::entityId).toList());
        assertThat(lawImpact.generatorVersion()).isEqualTo(ImpactOntology.generatorVersion());
        assertThat(lawImpact.classes())
                .contains(
                        "trade-policy", "sector:semiconductor", "target-family:finance", "target-type:market_movement");
        assertThat(lawImpact.classes()).doesNotContain("law_policy_change");
        assertThat(selected.ineligible()).containsKeys("IMPACT_EXPOSURE_LIMIT", "IMPACT_SELF_PAIR");
        assertThat(selected.only().getFirst().signals().reasonCodes()).contains(ImpactExposureSources.ORIGIN);
        assertThat(ImpactExposureSources.select(
                                miners,
                                minerExposure,
                                List.of(new ImpactExposureSources.Candidate(law, lawImpact)),
                                Set.of(),
                                0)
                        .only())
                .isEmpty();
        assertThat(lawExposure.role()).isEqualTo(CausalSignature.Role.EXPOSURE);
        assertThat(Map.of(law.eventId(), lawImpact, miners.eventId(), minerExposure))
                .hasSize(2);
    }

    @Test
    void directedTypePolicyCreatesGeneralCrossDomainRetrievalClasses() {
        var fundExposure =
                ImpactOntology.classes(facts(CandidateEventType.FUND_FLOW, "retail"), CausalSignature.Role.EXPOSURE);

        assertThat(ImpactOntology.classes(
                        facts(CandidateEventType.MARKET_MOVEMENT, "energy"), CausalSignature.Role.IMPACT))
                .containsAll(fundExposure.stream()
                        .filter(value -> value.startsWith("target-"))
                        .toList());
        assertThat(ImpactOntology.classes(
                        facts(CandidateEventType.ANALYST_ACTION, "technology"), CausalSignature.Role.IMPACT))
                .containsAll(fundExposure.stream()
                        .filter(value -> value.startsWith("target-"))
                        .toList());
        assertThat(ImpactOntology.classes(
                        facts(CandidateEventType.TECHNOLOGY_INTEGRATION, "health"), CausalSignature.Role.IMPACT))
                .containsAll(fundExposure.stream()
                        .filter(value -> value.startsWith("target-"))
                        .toList());
    }

    @Test
    void anOpenTypeProducesAStableBoundedSignatureInsteadOfFailingTheJob() {
        var typed = facts(CandidateEventType.MARKET_MOVEMENT, "technology");
        var open = new CandidateEventFacts(
                typed.eventId(),
                typed.eventFactsVersion(),
                typed.membershipVersion(),
                typed.snapshotVersion(),
                null,
                typed.timeStart(),
                typed.timeEndExclusive(),
                typed.timeGranularity(),
                typed.lifecycleStatus(),
                typed.consistencyStatus(),
                typed.identityStatus(),
                typed.entities(),
                typed.timeBasis(),
                typed.temporal(),
                "BITCOIN_PRICE_DROP",
                "UNCLASSIFIED",
                1);

        assertThat(ImpactOntology.classes(open, CausalSignature.Role.EXPOSURE))
                .containsExactly("open-type:bitcoin-price-drop", "sector:technology");
        assertThat(ImpactOntology.classes(open, CausalSignature.Role.IMPACT))
                .containsExactly("open-type:bitcoin-price-drop", "sector:technology");
    }

    private static CandidateEventFacts facts(CandidateEventType type, String sector) {
        return new CandidateEventFacts(
                UUID.randomUUID(),
                1,
                1,
                1,
                type,
                null,
                null,
                CandidateEventFacts.TimeGranularity.UNKNOWN,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of(new EntityFact(UUID.randomUUID(), "lei", 1, "ORGANIZATION", false, sector)));
    }
}
