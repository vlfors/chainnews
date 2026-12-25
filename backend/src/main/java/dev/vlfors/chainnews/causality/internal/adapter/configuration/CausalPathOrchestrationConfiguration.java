package dev.vlfors.chainnews.causality.internal.adapter.configuration;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathOrchestration;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisStoreMechanismPathNominator;
import dev.vlfors.chainnews.causality.internal.application.analysis.FinalizeCausalPath;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessCausalPathLeg;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessCausalPathPlanning;
import dev.vlfors.chainnews.causality.internal.application.analysis.ScheduleCausalPath;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalPathWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;
import dev.vlfors.chainnews.causality.internal.application.port.MechanismLegReviewer;
import dev.vlfors.chainnews.causality.internal.application.port.MechanismPathNominator;
import dev.vlfors.chainnews.causality.runtimemanifest.EffectiveRuntimeManifestReader;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CausalPathOrchestrationProperties.class)
@ConditionalOnProperty(
        prefix = "chainnews.causality.mediated-path-orchestration",
        name = "enabled",
        havingValue = "true")
class CausalPathOrchestrationConfiguration {
    @Bean
    MechanismPathNominator mechanismPathNominator(
            CausalAnalysisStore analyses, EffectiveRuntimeManifestReader runtimeManifests) {
        return new AnalysisStoreMechanismPathNominator(
                analyses, runtimeManifests.current().fingerprint());
    }

    @Bean
    CausalPathOrchestration causalPathOrchestration(CausalPathWorkStore store, CausalityClock clock) {
        return new ScheduleCausalPath(store, clock);
    }

    @Bean
    ProcessCausalPathPlanning processCausalPathPlanning(
            CausalPathWorkStore store,
            MechanismPathNominator nominator,
            CausalityClock clock,
            CausalPathOrchestrationProperties properties) {
        return new ProcessCausalPathPlanning(
                store, nominator, clock, properties.lease(), properties.retryDelay(), properties.maxAttempts());
    }

    @Bean
    ProcessCausalPathLeg processCausalPathLeg(
            CausalPathWorkStore store,
            MechanismLegReviewer reviewer,
            CausalityClock clock,
            CausalPathOrchestrationProperties properties) {
        return new ProcessCausalPathLeg(
                store, reviewer, clock, properties.lease(), properties.retryDelay(), properties.maxAttempts());
    }

    @Bean
    FinalizeCausalPath finalizeCausalPath(
            CausalPathWorkStore store, CausalityClock clock, CausalPathOrchestrationProperties properties) {
        return new FinalizeCausalPath(store, clock, properties.lease());
    }
}
