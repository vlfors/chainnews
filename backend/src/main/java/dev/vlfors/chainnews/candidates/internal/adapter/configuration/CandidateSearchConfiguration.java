package dev.vlfors.chainnews.candidates.internal.adapter.configuration;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateClaimLinkStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePendingPropositionStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePropositionLinkStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSearchTelemetry;
import dev.vlfors.chainnews.candidates.internal.application.port.ImpactSignatureStore;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateRankingPolicy;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateTypePolicy;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CommonEntityPolicy;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.application.generation.GenerateCandidateTarget;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateEventFactsStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateGenerationStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePoolReader;
import dev.vlfors.chainnews.candidates.internal.application.ranking.BoundedCandidatePool;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CandidateSearchProperties.class)
class CandidateSearchConfiguration {
    @Bean
    CandidateTypePolicy candidateTypePolicy() {
        return new CandidateTypePolicy();
    }

    @Bean
    CommonEntityPolicy commonEntityPolicy() {
        return new CommonEntityPolicy();
    }

    @Bean
    CandidateConfigurationSnapshot candidateConfigurationSnapshot(
            CandidateSearchProperties properties, CandidateTypePolicy typePolicy, CommonEntityPolicy entityPolicy) {
        return CandidateConfigurationSnapshot.create(properties, typePolicy, entityPolicy);
    }

    @Bean
    CandidateRankingPolicy candidateRankingPolicy(
            CandidateSearchProperties properties, CandidateTypePolicy typePolicy, CommonEntityPolicy entityPolicy) {
        var w = properties.weights();
        return new CandidateRankingPolicy(
                new CandidateRankingPolicy.Settings(
                        properties.window(),
                        CandidateEventFacts.TimeGranularity.valueOf(properties.maxTimeGranularity()),
                        properties.maxOngoingSourceAge(),
                        w.temporal(),
                        w.entity(),
                        w.type(),
                        properties.commonEntityWeight(),
                        properties.provisionalAnchorsEnabled()),
                typePolicy,
                entityPolicy);
    }

    @Bean
    BoundedCandidatePool boundedCandidatePool(
            CandidatePoolReader reader,
            CandidateRankingPolicy ranking,
            CommonEntityPolicy entityPolicy,
            CandidateSearchProperties properties) {
        return new BoundedCandidatePool(
                reader,
                ranking,
                entityPolicy,
                properties.maxAnchorEntities(),
                properties.maxSourcesPerEntity(),
                properties.maxPoolSize(),
                properties.hubFanOut(),
                properties.maxProvisionalAnchors());
    }

    @Bean
    GenerateCandidateTarget generateCandidateTarget(
            CandidateEventFactsStore factsStore,
            CandidateGenerationStore generationStore,
            BoundedCandidatePool pool,
            CandidateRankingPolicy ranking,
            CandidateConfigurationSnapshot snapshot,
            CandidateSearchTelemetry telemetry,
            CandidateClaimLinkStore claimLinks,
            CandidatePropositionLinkStore propositionLinks,
            CandidatePoolReader poolReader,
            ImpactSignatureStore impactSignatures,
            CandidatePendingPropositionStore pendingPropositions) {
        return new GenerateCandidateTarget(
                factsStore,
                generationStore,
                pool,
                ranking,
                snapshot,
                telemetry,
                claimLinks,
                propositionLinks,
                poolReader,
                impactSignatures,
                pendingPropositions);
    }
}
