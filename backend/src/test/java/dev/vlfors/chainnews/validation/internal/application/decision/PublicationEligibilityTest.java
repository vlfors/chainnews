package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.domain.EvidenceLevel;
import dev.vlfors.chainnews.validation.internal.domain.PublicationState;
import dev.vlfors.chainnews.validation.internal.domain.SchedulingState;
import dev.vlfors.chainnews.validation.internal.domain.SemanticState;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PublicationEligibilityTest {
    @Test
    void onlyCompletedCurrentAcceptedGroundedEvidenceCanBecomeActive() {
        for (var semantic : SemanticState.values()) {
            for (var scheduling : SchedulingState.values()) {
                for (var evidence : EvidenceLevel.values()) {
                    var result = PublicationEligibility.decide(semantic, scheduling, evidence, true, true, true);
                    var expected = semantic == SemanticState.ACCEPTED
                            && scheduling == SchedulingState.COMPLETED
                            && evidence != EvidenceLevel.HYPOTHESIZED;
                    assertThat(result == PublicationState.ACTIVE)
                            .as("%s x %s x %s", semantic, scheduling, evidence)
                            .isEqualTo(expected);
                }
            }
        }
    }

    @Test
    void budgetTechnicalStaleAndDisabledAuthorityNeverActivate() {
        assertThat(PublicationEligibility.decide(
                        SemanticState.PENDING,
                        SchedulingState.BUDGET_BLOCKED,
                        EvidenceLevel.SUPPORTED,
                        true,
                        true,
                        true))
                .isNotEqualTo(PublicationState.ACTIVE);
        assertThat(PublicationEligibility.decide(
                        SemanticState.TECHNICAL_BLOCKED,
                        SchedulingState.FAILED,
                        EvidenceLevel.SUPPORTED,
                        true,
                        true,
                        true))
                .isNotEqualTo(PublicationState.ACTIVE);
        assertThat(PublicationEligibility.decide(
                        SemanticState.ACCEPTED, SchedulingState.COMPLETED, EvidenceLevel.SUPPORTED, false, true, true))
                .isEqualTo(PublicationState.REVOKED);
        assertThat(PublicationEligibility.decide(
                        SemanticState.ACCEPTED, SchedulingState.COMPLETED, EvidenceLevel.SUPPORTED, true, false, true))
                .isEqualTo(PublicationState.SHADOW);
    }
}
