package dev.vlfors.chainnews.llmbudget.internal.adapter.configuration;

import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import dev.vlfors.chainnews.llmbudget.admission.PaidRunControl;
import dev.vlfors.chainnews.llmbudget.internal.adapter.persistence.JdbcPaidBudgetRepository;
import dev.vlfors.chainnews.llmbudget.internal.application.BudgetManifest;
import dev.vlfors.chainnews.llmbudget.internal.application.BudgetRepository;
import dev.vlfors.chainnews.llmbudget.internal.application.DefaultPaidCallGate;
import dev.vlfors.chainnews.llmbudget.internal.application.DefaultPaidRunControl;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PaidBudgetProperties.class)
class PaidBudgetConfiguration {
    @Bean
    @ConditionalOnProperty(
            prefix = "chainnews.paid-budget",
            name = "enabled",
            havingValue = "false",
            matchIfMissing = true)
    PaidCallGate disabledPaidCallGate() {
        return PaidCallGate.disabled();
    }

    @Bean
    @ConditionalOnProperty(prefix = "chainnews.paid-budget", name = "enabled", havingValue = "true")
    BudgetManifest paidBudgetManifest(PaidBudgetProperties properties) {
        return properties.manifest();
    }

    @Bean
    @ConditionalOnProperty(prefix = "chainnews.paid-budget", name = "enabled", havingValue = "true")
    BudgetRepository paidBudgetRepository(
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            BudgetManifest manifest,
            PaidBudgetProperties properties) {
        var transactions = new TransactionTemplate(transactionManager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return new JdbcPaidBudgetRepository(jdbc, transactions, manifest, properties.periodZone());
    }

    @Bean
    @ConditionalOnProperty(prefix = "chainnews.paid-budget", name = "enabled", havingValue = "true")
    PaidCallGate paidCallGate(BudgetRepository repository, PaidBudgetProperties properties) {
        return new DefaultPaidCallGate(repository, Clock.systemUTC(), properties.periodZone());
    }

    @Bean
    @ConditionalOnProperty(prefix = "chainnews.paid-budget", name = "enabled", havingValue = "true")
    PaidRunControl paidRunControl(BudgetRepository repository, BudgetManifest manifest) {
        return new DefaultPaidRunControl(repository, manifest, Clock.systemUTC());
    }

    @Bean
    @ConditionalOnProperty(prefix = "chainnews.paid-budget", name = "enabled", havingValue = "true")
    PaidBudgetMaintenance paidBudgetMaintenance(
            BudgetRepository repository, PaidRunControl runs, PaidBudgetProperties properties) {
        return new PaidBudgetMaintenance(repository, runs, properties, Clock.systemUTC());
    }
}
