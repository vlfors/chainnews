package dev.vlfors.chainnews;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.neo4j.Neo4jContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    /**
     * Live runs that must keep their data (news-stream runs) set {@code CHAINNEWS_TEST_EXTERNAL_STACK=true} and use the
     * persistent {@code compose.yaml} stack from {@code application.yaml} instead of throw-away containers.
     */
    static final String EXTERNAL_STACK = "chainnews.test.external-stack";

    static final String POSTGRES_IMAGE = "postgres:17-alpine";
    static final String NEO4J_IMAGE = "neo4j:2026.07.1-community";
    static final String KAFKA_IMAGE = "apache/kafka:4.1.0";

    @Bean
    @ServiceConnection
    @ConditionalOnProperty(name = EXTERNAL_STACK, havingValue = "false", matchIfMissing = true)
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer(POSTGRES_IMAGE);
    }

    @Bean
    @ServiceConnection
    @ConditionalOnProperty(name = EXTERNAL_STACK, havingValue = "false", matchIfMissing = true)
    Neo4jContainer neo4j() {
        return new Neo4jContainer(NEO4J_IMAGE).withAdminPassword("chainnews");
    }

    @Bean
    @ServiceConnection
    @ConditionalOnProperty(name = EXTERNAL_STACK, havingValue = "false", matchIfMissing = true)
    KafkaContainer kafka() {
        return new KafkaContainer(KAFKA_IMAGE);
    }
}
