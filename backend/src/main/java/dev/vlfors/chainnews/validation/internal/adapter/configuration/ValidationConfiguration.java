package dev.vlfors.chainnews.validation.internal.adapter.configuration;

import dev.vlfors.chainnews.causality.analysisresults.OpenCausalDecisionReader;
import dev.vlfors.chainnews.validation.acceptedrelations.RelationCaseFileReader;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPathReader;
import dev.vlfors.chainnews.validation.internal.application.casefile.ReadRelationCaseFile;
import dev.vlfors.chainnews.validation.internal.application.decision.ApplyModelReview;
import dev.vlfors.chainnews.validation.internal.application.decision.DecideCausalAssessment;
import dev.vlfors.chainnews.validation.internal.application.decision.PublishOpenCausalDecision;
import dev.vlfors.chainnews.validation.internal.application.decision.PublishShadowCausalDecisions;
import dev.vlfors.chainnews.validation.internal.application.decision.RevokeLlmRelations;
import dev.vlfors.chainnews.validation.internal.application.hypothesis.ReconcileEventIdentity;
import dev.vlfors.chainnews.validation.internal.application.hypothesis.InvalidateOpenHypothesis;
import dev.vlfors.chainnews.validation.internal.application.hypothesis.RegisterRelationHypotheses;
import dev.vlfors.chainnews.validation.internal.application.port.ActiveLlmRelationQuery;
import dev.vlfors.chainnews.validation.internal.application.port.CausalAnalysisResultLookup;
import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.application.port.ModelReviewApplicationAudit;
import dev.vlfors.chainnews.validation.internal.application.port.RelationDecisionPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.RelationHypothesisBindingPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationClock;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTelemetry;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTransactions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.function.Supplier;

/** Composition root: use cases stay framework-free and receive their ports here. */
@Configuration(proxyBeanMethods = false)
class ValidationConfiguration {
    @Bean
    ValidationTransactions validationTransactions(TransactionTemplate transactions) {
        return new ValidationTransactions() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return transactions.execute(status -> work.get());
            }
        };
    }

    @Bean
    ValidationClock validationClock() {
        return Instant::now;
    }

    @Bean
    RegisterRelationHypotheses registerRelationHypotheses(
            CausalDecisionStore store,
            RelationHypothesisBindingPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock,
            ValidationTelemetry telemetry,
            RelationDecisionPublisher decisionPublisher) {
        return new RegisterRelationHypotheses(store, publisher, transactions, clock, telemetry, decisionPublisher);
    }

    @Bean
    DecideCausalAssessment decideCausalAssessment(
            CausalDecisionStore store,
            CausalAnalysisResultLookup reader,
            RelationDecisionPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock,
            ValidationTelemetry telemetry,
            @Value("${chainnews.validation.revision-v2-enabled:false}") boolean revisionV2) {
        return new DecideCausalAssessment(store, reader, publisher, transactions, clock, telemetry, revisionV2);
    }

    @Bean
    ApplyModelReview applyModelReview(
            CausalDecisionStore store,
            RelationDecisionPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock,
            @Value("${chainnews.causality.adjudication-shadow-mode:true}") boolean adjudicationShadowMode,
            @Value("${chainnews.causality.adjudication-production-edges-enabled:false}") boolean productionEdgesEnabled,
            ModelReviewApplicationAudit audit) {
        return new ApplyModelReview(
                store, publisher, transactions, clock, adjudicationShadowMode, productionEdgesEnabled, audit);
    }

    @Bean
    PublishOpenCausalDecision publishOpenCausalDecision(
            OpenCausalDecisionReader reader,
            CausalDecisionStore store,
            RelationDecisionPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock,
            @Value("${chainnews.causality.adjudication-shadow-mode:true}") boolean adjudicationShadowMode,
            @Value("${chainnews.causality.adjudication-production-edges-enabled:false}")
                    boolean productionEdgesEnabled) {
        return new PublishOpenCausalDecision(
                reader, store, publisher, transactions, clock, !adjudicationShadowMode && productionEdgesEnabled);
    }

    @Bean
    PublishShadowCausalDecisions publishShadowCausalDecisions(
            CausalDecisionStore store,
            RelationDecisionPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock) {
        return new PublishShadowCausalDecisions(store, publisher, transactions, clock);
    }

    @Bean
    ReconcileEventIdentity reconcileEventIdentity(
            CausalDecisionStore store,
            RelationDecisionPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock,
            ValidationTelemetry telemetry) {
        return new ReconcileEventIdentity(store, publisher, transactions, clock, telemetry);
    }

    @Bean
    InvalidateOpenHypothesis invalidateOpenHypothesis(
            CausalDecisionStore store,
            RelationDecisionPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock) {
        return new InvalidateOpenHypothesis(store, publisher, transactions, clock);
    }

    @Bean
    RevokeLlmRelations revokeLlmRelations(
            ActiveLlmRelationQuery query,
            CausalDecisionStore store,
            RelationDecisionPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock,
            ValidationTelemetry telemetry) {
        return new RevokeLlmRelations(query, store, publisher, transactions, clock, telemetry);
    }

    @Bean
    RelationCaseFileReader relationCaseFileReader(
            CausalDecisionStore store,
            CausalAnalysisResultLookup reader,
            ValidationTransactions transactions,
            MediatedCausalPathReader paths) {
        return new ReadRelationCaseFile(store, reader, transactions, paths);
    }
}
