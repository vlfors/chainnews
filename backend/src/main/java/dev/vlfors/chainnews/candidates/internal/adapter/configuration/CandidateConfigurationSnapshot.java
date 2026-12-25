package dev.vlfors.chainnews.candidates.internal.adapter.configuration;

import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateTypePolicy;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CommonEntityPolicy;
import dev.vlfors.chainnews.candidates.internal.domain.Fingerprint;

import java.util.Objects;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSearchSettings;

public record CandidateConfigurationSnapshot(
        CandidateSearchProperties properties,
        Fingerprint typePolicyDigest,
        Fingerprint entityPolicyDigest,
        Fingerprint configFingerprint,
        String canonicalValue)
        implements CandidateSearchSettings {
    static CandidateConfigurationSnapshot create(
            CandidateSearchProperties properties, CandidateTypePolicy typePolicy, CommonEntityPolicy entityPolicy) {
        Objects.requireNonNull(properties);
        Objects.requireNonNull(typePolicy);
        Objects.requireNonNull(entityPolicy);
        if (!properties.typePolicyVersion().equals(CandidateTypePolicy.VERSION)
                || !properties.entityPolicyVersion().equals(CommonEntityPolicy.VERSION)) {
            throw new IllegalArgumentException("configured policy version is not supported by loaded artifact");
        }
        var typeDigest = Fingerprint.sha256(typePolicy.canonicalContent());
        var entityDigest = Fingerprint.sha256(entityPolicy.canonicalContent());
        var w = properties.weights();
        var canonical = String.join(
                "|",
                properties.searchVersion(),
                properties.typePolicyVersion(),
                typeDigest.value(),
                properties.entityPolicyVersion(),
                entityDigest.value(),
                properties.window().toString(),
                properties.maxTimeGranularity(),
                properties.maxOngoingSourceAge().toString(),
                properties.maxAnchorEntities().toString(),
                properties.maxSourcesPerEntity().toString(),
                properties.maxPoolSize().toString(),
                properties.topK().toString(),
                Double.toString(w.temporal()),
                Double.toString(w.entity()),
                Double.toString(w.type()),
                properties.commonEntityWeight().toString(),
                "article-claims=EXPLICIT:" + properties.maxClaimSourcesPerTarget()
                        + ";IMPLIED:"
                        + (properties.impliedClaimsEnabled()
                                ? properties.maxImpliedClaimSourcesPerTarget().toString()
                                : "off"),
                "hub-fan-out=" + properties.hubFanOut(),
                "provisional-anchors="
                        + (properties.provisionalAnchorsEnabled()
                                ? properties.maxProvisionalAnchors().toString()
                                : "off"),
                "proposition-v2="
                        + (properties.propositionV2Enabled()
                                ? properties.propositionSourceQuota().toString()
                                : "off"),
                "unknown-time-quota=" + properties.unknownTimeSourceQuota(),
                "impact-exposure="
                        + (properties.impactExposureEnabled()
                                ? properties.impactExposureQuota() + "/" + properties.impactExposureTopN()
                                : "off"));
        return new CandidateConfigurationSnapshot(
                properties, typeDigest, entityDigest, Fingerprint.sha256(canonical), canonical);
    }

    @Override
    public long configGeneration() {
        return properties.configGeneration();
    }

    @Override
    public String searchVersion() {
        return properties.searchVersion();
    }

    @Override
    public int topK() {
        return properties.topK();
    }

    @Override
    public int auditTopM() {
        return properties.auditTopM();
    }

    @Override
    public int maxClaimSourcesPerTarget() {
        return properties.maxClaimSourcesPerTarget();
    }

    @Override
    public boolean impliedClaimsEnabled() {
        return properties.impliedClaimsEnabled();
    }

    @Override
    public int maxImpliedClaimSourcesPerTarget() {
        return properties.maxImpliedClaimSourcesPerTarget();
    }

    @Override
    public boolean propositionV2Enabled() {
        return properties.propositionV2Enabled();
    }

    @Override
    public int propositionSourceQuota() {
        return properties.propositionSourceQuota();
    }

    @Override
    public int unknownTimeSourceQuota() {
        return properties.unknownTimeSourceQuota();
    }

    @Override
    public boolean impactExposureEnabled() {
        return properties.impactExposureEnabled();
    }

    @Override
    public int impactExposureQuota() {
        return properties.impactExposureQuota();
    }

    @Override
    public int impactExposureTopN() {
        return properties.impactExposureTopN();
    }

    @Override
    public double impactExposureDailyBudgetUsd() {
        return properties.impactExposureDailyBudgetUsd();
    }

    @Override
    public int unresolvedClassificationQuota() {
        return properties.unresolvedClassificationQuota();
    }

    @Override
    public Object auditSnapshot() {
        return this;
    }
}
