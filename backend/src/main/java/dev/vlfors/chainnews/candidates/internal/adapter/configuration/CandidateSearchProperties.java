package dev.vlfors.chainnews.candidates.internal.adapter.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.time.Duration;
import java.util.List;

@ConfigurationProperties("chainnews.candidates")
public record CandidateSearchProperties(
        Boolean enabled,
        Long configGeneration,
        String searchVersion,
        String typePolicyVersion,
        String entityPolicyVersion,
        Duration window,
        String maxTimeGranularity,
        Duration maxOngoingSourceAge,
        Integer maxAnchorEntities,
        Integer maxSourcesPerEntity,
        Integer maxPoolSize,
        Integer topK,
        Integer auditTopM,
        Duration auditRetention,
        Weights weights,
        Double commonEntityWeight,
        Integer maxClaimSourcesPerTarget,
        Boolean impliedClaimsEnabled,
        Integer maxImpliedClaimSourcesPerTarget,
        Integer hubFanOut,
        Boolean provisionalAnchorsEnabled,
        Integer maxProvisionalAnchors,
        Boolean propositionV2Enabled,
        Integer propositionSourceQuota,
        Integer unknownTimeSourceQuota,
        Boolean impactExposureEnabled,
        Integer impactExposureQuota,
        Integer impactExposureTopN,
        Double impactExposureDailyBudgetUsd,
        Integer unresolvedClassificationQuota) {
    /** Settings without the REL-37 provisional-anchor options keep them off. */
    public CandidateSearchProperties(
            Boolean enabled,
            Long configGeneration,
            String searchVersion,
            String typePolicyVersion,
            String entityPolicyVersion,
            Duration window,
            String maxTimeGranularity,
            Duration maxOngoingSourceAge,
            Integer maxAnchorEntities,
            Integer maxSourcesPerEntity,
            Integer maxPoolSize,
            Integer topK,
            Integer auditTopM,
            Duration auditRetention,
            Weights weights,
            Double commonEntityWeight,
            Integer maxClaimSourcesPerTarget,
            Boolean impliedClaimsEnabled,
            Integer maxImpliedClaimSourcesPerTarget,
            Integer hubFanOut) {
        this(
                enabled,
                configGeneration,
                searchVersion,
                typePolicyVersion,
                entityPolicyVersion,
                window,
                maxTimeGranularity,
                maxOngoingSourceAge,
                maxAnchorEntities,
                maxSourcesPerEntity,
                maxPoolSize,
                topK,
                auditTopM,
                auditRetention,
                weights,
                commonEntityWeight,
                maxClaimSourcesPerTarget,
                impliedClaimsEnabled,
                maxImpliedClaimSourcesPerTarget,
                hubFanOut,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    /** Settings without the REL-36 hub threshold use its default. */
    public CandidateSearchProperties(
            Boolean enabled,
            Long configGeneration,
            String searchVersion,
            String typePolicyVersion,
            String entityPolicyVersion,
            Duration window,
            String maxTimeGranularity,
            Duration maxOngoingSourceAge,
            Integer maxAnchorEntities,
            Integer maxSourcesPerEntity,
            Integer maxPoolSize,
            Integer topK,
            Integer auditTopM,
            Duration auditRetention,
            Weights weights,
            Double commonEntityWeight,
            Integer maxClaimSourcesPerTarget,
            Boolean impliedClaimsEnabled,
            Integer maxImpliedClaimSourcesPerTarget) {
        this(
                enabled,
                configGeneration,
                searchVersion,
                typePolicyVersion,
                entityPolicyVersion,
                window,
                maxTimeGranularity,
                maxOngoingSourceAge,
                maxAnchorEntities,
                maxSourcesPerEntity,
                maxPoolSize,
                topK,
                auditTopM,
                auditRetention,
                weights,
                commonEntityWeight,
                maxClaimSourcesPerTarget,
                impliedClaimsEnabled,
                maxImpliedClaimSourcesPerTarget,
                null);
    }

    /** Settings without article-claim sources use the default claim limit. */
    public CandidateSearchProperties(
            Boolean enabled,
            Long configGeneration,
            String searchVersion,
            String typePolicyVersion,
            String entityPolicyVersion,
            Duration window,
            String maxTimeGranularity,
            Duration maxOngoingSourceAge,
            Integer maxAnchorEntities,
            Integer maxSourcesPerEntity,
            Integer maxPoolSize,
            Integer topK,
            Integer auditTopM,
            Duration auditRetention,
            Weights weights,
            Double commonEntityWeight) {
        this(
                enabled,
                configGeneration,
                searchVersion,
                typePolicyVersion,
                entityPolicyVersion,
                window,
                maxTimeGranularity,
                maxOngoingSourceAge,
                maxAnchorEntities,
                maxSourcesPerEntity,
                maxPoolSize,
                topK,
                auditTopM,
                auditRetention,
                weights,
                commonEntityWeight,
                null);
    }

    /** Settings without IMPLIED claim options use the defaults (enabled, same limit as EXPLICIT). */
    public CandidateSearchProperties(
            Boolean enabled,
            Long configGeneration,
            String searchVersion,
            String typePolicyVersion,
            String entityPolicyVersion,
            Duration window,
            String maxTimeGranularity,
            Duration maxOngoingSourceAge,
            Integer maxAnchorEntities,
            Integer maxSourcesPerEntity,
            Integer maxPoolSize,
            Integer topK,
            Integer auditTopM,
            Duration auditRetention,
            Weights weights,
            Double commonEntityWeight,
            Integer maxClaimSourcesPerTarget) {
        this(
                enabled,
                configGeneration,
                searchVersion,
                typePolicyVersion,
                entityPolicyVersion,
                window,
                maxTimeGranularity,
                maxOngoingSourceAge,
                maxAnchorEntities,
                maxSourcesPerEntity,
                maxPoolSize,
                topK,
                auditTopM,
                auditRetention,
                weights,
                commonEntityWeight,
                maxClaimSourcesPerTarget,
                null,
                null);
    }

    @ConstructorBinding
    public CandidateSearchProperties {
        maxClaimSourcesPerTarget = maxClaimSourcesPerTarget == null ? 10 : maxClaimSourcesPerTarget;
        if (maxClaimSourcesPerTarget < 0 || maxClaimSourcesPerTarget > 100) {
            throw new IllegalArgumentException("maxClaimSourcesPerTarget must be within [0,100]");
        }
        impliedClaimsEnabled = impliedClaimsEnabled == null || impliedClaimsEnabled;
        hubFanOut = hubFanOut == null ? 50 : hubFanOut;
        if (hubFanOut < 0) throw new IllegalArgumentException("hubFanOut must not be negative");
        provisionalAnchorsEnabled = provisionalAnchorsEnabled != null && provisionalAnchorsEnabled;
        maxProvisionalAnchors = maxProvisionalAnchors == null ? 3 : maxProvisionalAnchors;
        if (maxProvisionalAnchors < 0 || maxProvisionalAnchors > 32) {
            throw new IllegalArgumentException("maxProvisionalAnchors must be within [0,32]");
        }
        maxImpliedClaimSourcesPerTarget =
                maxImpliedClaimSourcesPerTarget == null ? maxClaimSourcesPerTarget : maxImpliedClaimSourcesPerTarget;
        if (maxImpliedClaimSourcesPerTarget < 0 || maxImpliedClaimSourcesPerTarget > 100) {
            throw new IllegalArgumentException("maxImpliedClaimSourcesPerTarget must be within [0,100]");
        }
        propositionV2Enabled = Boolean.TRUE.equals(propositionV2Enabled);
        propositionSourceQuota = propositionSourceQuota == null ? maxClaimSourcesPerTarget : propositionSourceQuota;
        if (propositionSourceQuota < 0 || propositionSourceQuota > 100) {
            throw new IllegalArgumentException("propositionSourceQuota must be within [0,100]");
        }
        unknownTimeSourceQuota = unknownTimeSourceQuota == null ? 0 : unknownTimeSourceQuota;
        if (unknownTimeSourceQuota < 0 || unknownTimeSourceQuota > 100) {
            throw new IllegalArgumentException("unknownTimeSourceQuota must be within [0,100]");
        }
        impactExposureEnabled = Boolean.TRUE.equals(impactExposureEnabled);
        impactExposureQuota = impactExposureQuota == null ? 0 : impactExposureQuota;
        impactExposureTopN = impactExposureTopN == null ? 50 : impactExposureTopN;
        impactExposureDailyBudgetUsd = impactExposureDailyBudgetUsd == null ? 0d : impactExposureDailyBudgetUsd;
        if (impactExposureQuota < 0
                || impactExposureQuota > 100
                || impactExposureTopN < 0
                || impactExposureTopN > 500) {
            throw new IllegalArgumentException("impact exposure quota must be within [0,100] and top-N within [0,500]");
        }
        if (!Double.isFinite(impactExposureDailyBudgetUsd) || impactExposureDailyBudgetUsd < 0) {
            throw new IllegalArgumentException("impact exposure budget must be zero or positive");
        }
        // REL-124: retained only so old deployments can bind the property during a rolling upgrade. Selection
        // ignores it; the default is above the supported top-K and therefore cannot act as an admission gate.
        unresolvedClassificationQuota = unresolvedClassificationQuota == null ? 100 : unresolvedClassificationQuota;
        if (unresolvedClassificationQuota < 0 || unresolvedClassificationQuota > 100) {
            throw new IllegalArgumentException("unresolvedClassificationQuota must be within [0,100]");
        }
        enabled = enabled == null || enabled;
        configGeneration = configGeneration == null ? 1 : configGeneration;
        searchVersion = defaultText(searchVersion, "candidate-search-v3-open-endpoints");
        typePolicyVersion = defaultText(typePolicyVersion, "candidate-type-compatibility-v3");
        entityPolicyVersion = defaultText(entityPolicyVersion, "candidate-entity-policy-v6");
        window = window == null ? Duration.ofDays(30) : window;
        maxTimeGranularity = defaultText(maxTimeGranularity, "MONTH");
        maxOngoingSourceAge = maxOngoingSourceAge == null ? Duration.ofDays(180) : maxOngoingSourceAge;
        maxAnchorEntities = maxAnchorEntities == null ? 32 : maxAnchorEntities;
        maxSourcesPerEntity = maxSourcesPerEntity == null ? 100 : maxSourcesPerEntity;
        maxPoolSize = maxPoolSize == null ? 500 : maxPoolSize;
        topK = topK == null ? 20 : topK;
        auditTopM = auditTopM == null ? 100 : auditTopM;
        auditRetention = auditRetention == null ? Duration.ofDays(90) : auditRetention;
        weights = weights == null ? new Weights(null, null, null) : weights;
        commonEntityWeight = commonEntityWeight == null ? 0.25 : commonEntityWeight;
        if (!ALLOWED_GRANULARITIES.contains(maxTimeGranularity)) {
            throw new IllegalArgumentException("maxTimeGranularity must be one of " + ALLOWED_GRANULARITIES);
        }
        validate(
                configGeneration,
                window,
                maxOngoingSourceAge,
                maxAnchorEntities,
                maxSourcesPerEntity,
                maxPoolSize,
                topK,
                auditTopM,
                auditRetention,
                weights,
                commonEntityWeight);
    }

    /** UNKNOWN is never an admissible limit: it would admit Events without a usable time. */
    private static final List<String> ALLOWED_GRANULARITIES = List.of("INSTANT", "DAY", "MONTH", "YEAR");

    private static void validate(
            long generation,
            Duration window,
            Duration ongoing,
            int anchors,
            int perEntity,
            int pool,
            int topK,
            int auditTopM,
            Duration retention,
            Weights weights,
            double commonWeight) {
        if (generation <= 0 || anchors <= 0 || perEntity <= 0 || pool <= 0 || topK <= 0)
            throw new IllegalArgumentException("candidate limits and generation must be positive");
        if ((long) anchors * perEntity > 10_000)
            throw new IllegalArgumentException("anchor pool safety limit exceeded");
        if (topK > pool || auditTopM < topK) throw new IllegalArgumentException("topK must fit pool and auditTopM");
        if (window.isZero()
                || window.isNegative()
                || ongoing.isZero()
                || ongoing.isNegative()
                || retention.isZero()
                || retention.isNegative()) throw new IllegalArgumentException("durations must be positive");
        if (commonWeight <= 0 || commonWeight > 1 || weights.sum() <= 0)
            throw new IllegalArgumentException("invalid scoring weights");
    }

    private static String defaultText(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value.strip();
    }

    public record Weights(Double temporal, Double entity, Double type) {
        public Weights {
            temporal = temporal == null ? 0.35 : temporal;
            entity = entity == null ? 0.45 : entity;
            type = type == null ? 0.20 : type;
            if (!valid(temporal) || !valid(entity) || !valid(type))
                throw new IllegalArgumentException("weights must be finite and non-negative");
        }

        double sum() {
            return temporal + entity + type;
        }

        private static boolean valid(double value) {
            return Double.isFinite(value) && value >= 0;
        }
    }
}
