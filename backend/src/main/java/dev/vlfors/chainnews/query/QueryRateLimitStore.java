package dev.vlfors.chainnews.query;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnProperty(prefix = "chainnews.query", name = "enabled", havingValue = "true")
final class QueryRateLimitStore {
    enum Family {
        EVENTS,
        CHAINS,
        CHAIN_DETAIL
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;

    QueryRateLimitStore(JdbcClient jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setTimeout(1);
    }

    /** Returns 0 on admission, a positive Retry-After, or -1 when the shared store is full. */
    int admit(byte[] clientKey, Family family) {
        return transaction.execute(status -> {
            jdbc.sql("SET LOCAL statement_timeout = '250ms'").update();
            jdbc.sql("SET LOCAL lock_timeout = '50ms'").update();
            return jdbc.sql("SELECT consume_public_query_quota(:clientKey, :family)")
                    .param("clientKey", clientKey)
                    .param("family", family.name())
                    .query(Integer.class)
                    .single();
        });
    }
}
