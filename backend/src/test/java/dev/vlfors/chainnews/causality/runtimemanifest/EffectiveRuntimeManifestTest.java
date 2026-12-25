package dev.vlfors.chainnews.causality.runtimemanifest;

import dev.vlfors.chainnews.causality.internal.adapter.configuration.EffectiveRuntimeManifestEnvironment;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EffectiveRuntimeManifestTest {
    @Test
    void equivalentEffectiveProfilesHaveOneSemanticFingerprintDespiteDifferentProvenance() {
        var first = new MockEnvironment()
                .withProperty("chainnews.causality.standard-model-route", "openai/luna")
                .withProperty("chainnews.candidates.proposition-source-quota", "10")
                .withProperty("chainnews.causality.luna-input-cost-per-million-usd", "1.0")
                .withProperty("chainnews.causality.group-quiet-period", "PT300S");
        var second = new MockEnvironment()
                .withProperty("chainnews.candidates.proposition-source-quota", "10")
                .withProperty("chainnews.causality.luna-input-cost-per-million-usd", "1")
                .withProperty("chainnews.causality.group-quiet-period", "PT5M")
                .withProperty("chainnews.causality.standard-model-route", "openai/luna");

        var a = EffectiveRuntimeManifestEnvironment.capture(
                first, Map.of("flywaySchemaVersion", "95", "runScope", "benchmark"));
        var b = EffectiveRuntimeManifestEnvironment.capture(
                second, Map.of("flywaySchemaVersion", "96", "runScope", "production"));

        assertThat(a.fingerprint()).isEqualTo(b.fingerprint());
        assertThat(a.diff(b)).isEmpty();
        assertThat(a.document()).containsKeys("version", "provenance", "effective", "fingerprint");
    }

    @Test
    void materialChannelModelPolicyQuotaAndActivationChangesProducePathDiffs() {
        var tested = EffectiveRuntimeManifestEnvironment.capture(new MockEnvironment(), Map.of());
        var production = EffectiveRuntimeManifestEnvironment.capture(
                new MockEnvironment()
                        .withProperty("chainnews.events.extraction.enabled", "true")
                        .withProperty("chainnews.causality.terra-model-route", "openai/terra")
                        .withProperty("chainnews.causality.quality-gate-version", "quality-v2")
                        .withProperty("chainnews.candidates.proposition-source-quota", "7")
                        .withProperty("chainnews.causality.adjudication-production-edges-enabled", "true"),
                Map.of());

        assertThat(production.fingerprint()).isNotEqualTo(tested.fingerprint());
        assertThat(production.diff(tested))
                .extracting(EffectiveRuntimeManifest.Change::path)
                .contains(
                        "channels.eventExtraction",
                        "models.terraRoleSelector",
                        "promptsAndPolicies.qualityGate",
                        "limits.propositionSourceQuota",
                        "featureFlags.productionEdges");
    }

    @Test
    void providerCredentialsCanOnlyAffectRouteAvailabilityAndNeverEnterTheDocument() {
        var secret = "sk-secret-that-must-not-leak";
        var manifest = EffectiveRuntimeManifestEnvironment.capture(
                new MockEnvironment()
                        .withProperty("chainnews.causality.terra-routing.enabled", "true")
                        .withProperty("chainnews.causality.terra-routing.groq-api-key", secret)
                        .withProperty("chainnews.causality.terra-routing.cloudflare-account-id", "account-secret")
                        .withProperty("chainnews.causality.terra-routing.cloudflare-api-token", "token-secret")
                        .withProperty("chainnews.openrouter.api-key", "openrouter-secret"),
                Map.of());

        var printable = manifest.document().toString();
        assertThat(printable)
                .doesNotContain(
                        secret,
                        "account-secret",
                        "token-secret",
                        "openrouter-secret",
                        "api-key",
                        "apiToken",
                        "credential",
                        "header");
        assertThat(printable).contains("provider=groq", "provider=cloudflare", "provider=openrouter");
    }

    @Test
    void productionCompatibilityIsFailClosed() {
        var manifest = EffectiveRuntimeManifestEnvironment.capture(new MockEnvironment(), Map.of());

        manifest.requireCompatibleFingerprint(manifest.fingerprint());
        assertThatThrownBy(() -> manifest.requireCompatibleFingerprint(""))
                .hasMessageContaining("tested runtime fingerprint is required");
        assertThatThrownBy(() -> manifest.requireCompatibleFingerprint("0".repeat(64)))
                .hasMessageContaining("fingerprint mismatch");
    }
}
