package dev.vlfors.chainnews.candidates.internal.adapter.configuration;

import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateTypePolicy;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CommonEntityPolicy;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CandidateSearchPropertiesTest {
    @Test
    void suppliesSpecifiedMvpDefaultsAndStableSemanticFingerprint() {
        var properties = defaults();
        var first =
                CandidateConfigurationSnapshot.create(properties, new CandidateTypePolicy(), new CommonEntityPolicy());
        var changedGeneration = CandidateConfigurationSnapshot.create(
                new CandidateSearchProperties(
                        null, 2L, null, null, null, null, null, null, null, null, null, null, null, null, null, null),
                new CandidateTypePolicy(),
                new CommonEntityPolicy());

        assertThat(properties.window()).isEqualTo(Duration.ofDays(30));
        assertThat(properties.maxOngoingSourceAge()).isEqualTo(Duration.ofDays(180));
        assertThat(properties.topK()).isEqualTo(20);
        assertThat(properties.unresolvedClassificationQuota()).isEqualTo(100);
        assertThat(first.configFingerprint()).isEqualTo(changedGeneration.configFingerprint());
    }

    @Test
    void validatesPoolSafetyAndAuditBound() {
        assertThatThrownBy(() -> new CandidateSearchProperties(
                        null, null, null, null, null, null, null, null, 101, 100, null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CandidateSearchProperties(
                        null, null, null, null, null, null, null, null, null, null, null, 20, 19, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsAnInadmissibleTimeGranularityLimit() {
        assertThatThrownBy(() -> new CandidateSearchProperties(
                        null, null, null, null, null, null, "UNKNOWN", null, null, null, null, null, null, null, null,
                        null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CandidateSearchProperties(
                        null, null, null, null, null, null, "WEEK", null, null, null, null, null, null, null, null,
                        null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new CandidateSearchProperties(
                                null, null, null, null, null, null, "YEAR", null, null, null, null, null, null, null,
                                null, null)
                        .maxTimeGranularity())
                .isEqualTo("YEAR");
    }

    @Test
    void impliedClaimsDefaultOnWithTheExplicitLimitAndTheirSwitchChangesTheFingerprint() {
        var defaults = defaults();
        assertThat(defaults.impliedClaimsEnabled()).isTrue();
        assertThat(defaults.maxImpliedClaimSourcesPerTarget()).isEqualTo(defaults.maxClaimSourcesPerTarget());
        var off = new CandidateSearchProperties(
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                false, null);
        var on = CandidateConfigurationSnapshot.create(defaults, new CandidateTypePolicy(), new CommonEntityPolicy());
        var disabled = CandidateConfigurationSnapshot.create(off, new CandidateTypePolicy(), new CommonEntityPolicy());
        assertThat(on.canonicalValue())
                .contains("article-claims=EXPLICIT:10;IMPLIED:10|hub-fan-out=50" + "|provisional-anchors=off");
        assertThat(defaults.provisionalAnchorsEnabled()).isFalse();
        assertThat(defaults.maxProvisionalAnchors()).isEqualTo(3);
        assertThat(disabled.canonicalValue()).contains("article-claims=EXPLICIT:10;IMPLIED:off");
        assertThat(disabled.impliedClaimsEnabled()).isFalse();
        assertThat(disabled.configFingerprint()).isNotEqualTo(on.configFingerprint());
        assertThatThrownBy(() -> new CandidateSearchProperties(
                        null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                        null, null, 101))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static CandidateSearchProperties defaults() {
        return new CandidateSearchProperties(
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }
}
