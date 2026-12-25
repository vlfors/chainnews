package dev.vlfors.chainnews.candidates.internal.application.ranking;

import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.HashSet;

import static org.assertj.core.api.Assertions.assertThat;

class CandidateTypePolicyTest {
    private final CandidateTypePolicy policy = new CandidateTypePolicy();

    @Test
    void everyDirectedPairHasOneFamilyAndARationaleOutsideTheDigest() {
        var families = new HashSet<CandidateEventType>();
        for (var source : CandidateEventType.values()) {
            assertThat(policy.family(source)).isNotNull();
            families.add(source);
            for (var target : CandidateEventType.values()) {
                var decision = policy.decision(source, target);
                assertThat(decision.score()).isBetween(0.0, 1.0);
                assertThat(decision.rationale()).isNotBlank();
                assertThat(policy.score(source, target)).isEqualTo(decision.score());
            }
        }
        assertThat(families).hasSize(CandidateEventType.values().length);
        assertThat(policy.score(CandidateEventType.NATURAL_DISASTER, CandidateEventType.INFRASTRUCTURE_FAILURE))
                .isPositive();
        assertThat(policy.score(CandidateEventType.INFRASTRUCTURE_FAILURE, CandidateEventType.MARKET_MOVEMENT))
                .isPositive();
        assertThat(policy.score(CandidateEventType.MARKET_MOVEMENT, CandidateEventType.MARKET_MOVEMENT))
                .isPositive();
        assertThat(policy.score(CandidateEventType.NATURAL_DISASTER, CandidateEventType.LEADERSHIP_CHANGE))
                .isZero();
        assertThat(policy.canonicalContent()).doesNotContain("disaster can disable");
    }

    /** REL-64: a supply decision moves the commodity price; a price move may also trigger a supply decision. */
    @Test
    void productionChangeLinksToMarketMovementsBothWays() {
        var policy = new CandidateTypePolicy();
        Assertions.assertThat(policy.score(CandidateEventType.PRODUCTION_CHANGE, CandidateEventType.MARKET_MOVEMENT))
                .isEqualTo(0.95);
        Assertions.assertThat(policy.score(CandidateEventType.MARKET_MOVEMENT, CandidateEventType.PRODUCTION_CHANGE))
                .isPositive();
        Assertions.assertThat(CandidateTypePolicy.VERSION).isEqualTo("candidate-type-compatibility-v3");
    }
}
