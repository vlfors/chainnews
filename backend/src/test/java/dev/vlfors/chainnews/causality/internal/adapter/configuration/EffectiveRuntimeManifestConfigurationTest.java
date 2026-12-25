package dev.vlfors.chainnews.causality.internal.adapter.configuration;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EffectiveRuntimeManifestConfigurationTest {
    private final EffectiveRuntimeManifestConfiguration configuration = new EffectiveRuntimeManifestConfiguration();

    @Test
    void releaseGateRejectsAProfileDifferentFromTheTestedFingerprint() {
        var environment = pricedEnvironment()
                .withProperty("chainnews.runtime.release-gate-enabled", "true")
                .withProperty("chainnews.runtime.tested-profile-fingerprint", "0".repeat(64));
        var manifest = EffectiveRuntimeManifestEnvironment.capture(environment, Map.of());

        assertThatThrownBy(() -> configuration
                        .effectiveRuntimeProductionGate(() -> manifest, environment)
                        .afterSingletonsInstantiated())
                .hasMessageContaining("fingerprint mismatch");
    }

    @Test
    void releaseGateRejectsMissingRequiredPriceDataEvenWhenTheFingerprintMatches() {
        var environment = new MockEnvironment().withProperty("chainnews.runtime.release-gate-enabled", "true");
        var manifest = EffectiveRuntimeManifestEnvironment.capture(environment, Map.of());
        environment.withProperty("chainnews.runtime.tested-profile-fingerprint", manifest.fingerprint());

        assertThatThrownBy(() -> configuration
                        .effectiveRuntimeProductionGate(() -> manifest, environment)
                        .afterSingletonsInstantiated())
                .hasMessageContaining("cost data");
    }

    @Test
    void matchingPricedProfilePassesTheReleaseGate() {
        var environment = pricedEnvironment().withProperty("chainnews.runtime.release-gate-enabled", "true");
        var manifest = EffectiveRuntimeManifestEnvironment.capture(environment, Map.of());
        environment.withProperty("chainnews.runtime.tested-profile-fingerprint", manifest.fingerprint());

        configuration
                .effectiveRuntimeProductionGate(() -> manifest, environment)
                .afterSingletonsInstantiated();
    }

    @Test
    void productionEdgesDoNotActivateTheReleaseGateDuringDevelopment() {
        var environment = new MockEnvironment()
                .withProperty("chainnews.causality.adjudication-production-edges-enabled", "true")
                .withProperty("chainnews.runtime.release-gate-enabled", "false");
        var manifest = EffectiveRuntimeManifestEnvironment.capture(environment, Map.of());

        assertThatCode(() -> configuration
                        .effectiveRuntimeProductionGate(() -> manifest, environment)
                        .afterSingletonsInstantiated())
                .doesNotThrowAnyException();
    }

    private static MockEnvironment pricedEnvironment() {
        return new MockEnvironment()
                .withProperty("chainnews.causality.adjudication-daily-budget-usd", "3")
                .withProperty("chainnews.causality.terra-input-cost-per-million-usd", "1")
                .withProperty("chainnews.causality.terra-output-cost-per-million-usd", "2")
                .withProperty("chainnews.causality.sol-input-cost-per-million-usd", "3")
                .withProperty("chainnews.causality.sol-output-cost-per-million-usd", "4");
    }
}
