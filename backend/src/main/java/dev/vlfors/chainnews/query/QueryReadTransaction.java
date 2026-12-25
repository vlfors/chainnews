package dev.vlfors.chainnews.query;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.function.Function;

@Component
@ConditionalOnProperty(prefix = "chainnews.query", name = "enabled", havingValue = "true")
class QueryReadTransaction {
    private static final Duration REQUEST_BUDGET = Duration.ofMillis(750);
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;

    QueryReadTransaction(JdbcClient jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        transactions = new TransactionTemplate(transactionManager);
        transactions.setReadOnly(true);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        transactions.setTimeout(1);
    }

    <T> T read(long startedAtNanos, Function<Runnable, T> work) {
        Runnable checkDeadline = () -> {
            if (System.nanoTime() - startedAtNanos >= REQUEST_BUDGET.toNanos()) {
                throw new QueryFailure(QueryFailure.Code.SERVICE_OVERLOADED);
            }
        };
        checkDeadline.run();
        return transactions.execute(status -> {
            checkDeadline.run();
            jdbc.sql("SET LOCAL statement_timeout = '250ms'").update();
            T result = work.apply(checkDeadline);
            checkDeadline.run();
            return result;
        });
    }
}
