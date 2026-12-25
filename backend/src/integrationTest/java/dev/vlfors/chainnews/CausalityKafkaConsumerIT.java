package dev.vlfors.chainnews;

import org.apache.kafka.clients.consumer.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * REL-08: the causality consumers through a real Kafka broker. A valid validation request is registered once even
 * when redelivered; a malformed payload goes to the dead-letter topic without retries.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class CausalityKafkaConsumerIT {
    private static final String TOPIC = "causal-model-review.requested.v1";
    private static final Duration WAIT = Duration.ofSeconds(60);

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    ConsumerFactory<String, String> consumers;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ObjectMapper objectMapper;

    @Test
    void validRequestIsRegisteredOnceEvenWhenRedelivered() throws Exception {
        var messageId = UUID.randomUUID();
        var payload = request(messageId);

        kafka.send(TOPIC, messageId.toString(), payload).get(15, TimeUnit.SECONDS);
        awaitRequests(messageId, 1);
        kafka.send(TOPIC, messageId.toString(), payload).get(15, TimeUnit.SECONDS);
        // A second, unrelated message proves the consumer moved past the redelivery.
        var marker = UUID.randomUUID();
        kafka.send(TOPIC, marker.toString(), request(marker)).get(15, TimeUnit.SECONDS);
        awaitRequests(marker, 1);

        assertThat(requests(messageId)).as("redelivery is idempotent").isEqualTo(1);
    }

    @Test
    void malformedPayloadGoesToTheDeadLetterTopic() throws Exception {
        var key = "malformed-" + UUID.randomUUID();
        try (Consumer<String, String> dlt = consumers.createConsumer("causality-dlt-it-" + UUID.randomUUID(), "it")) {
            dlt.subscribe(List.of(TOPIC + ".DLT"));
            dlt.poll(Duration.ofSeconds(2));
            kafka.send(TOPIC, key, "{\"messageId\": \"not-a-uuid\"").get(15, TimeUnit.SECONDS);

            var deadline = Instant.now().plus(WAIT);
            var found = false;
            while (!found && Instant.now().isBefore(deadline)) {
                for (var record : dlt.poll(Duration.ofSeconds(2))) {
                    found |= key.equals(record.key());
                }
            }
            assertThat(found).as("malformed payload dead-lettered").isTrue();
        }
    }

    private String request(UUID messageId) {
        var message = new LinkedHashMap<String, Object>();
        message.put("messageId", messageId);
        message.put("schemaVersion", 1);
        message.put("decisionId", UUID.randomUUID());
        message.put("decisionVersion", 1);
        message.put("hypothesisId", UUID.randomUUID());
        message.put("analysisId", UUID.randomUUID());
        message.put("candidateId", UUID.randomUUID());
        message.put("targetGeneration", 1);
        message.put("sourceEventId", UUID.randomUUID());
        message.put("targetEventId", UUID.randomUUID());
        message.put("reasonCodes", List.of("TEMPORAL_INDETERMINATE"));
        message.put("verificationReport", Map.of("outcome", "DEFER"));
        message.put("inputFingerprint", "e".repeat(64));
        message.put("correlationId", UUID.randomUUID());
        message.put("causationId", UUID.randomUUID());
        message.put("requestedAt", Instant.now());
        return objectMapper.writeValueAsString(message);
    }

    private void awaitRequests(UUID requestId, long expected) throws InterruptedException {
        var deadline = Instant.now().plus(WAIT);
        while (requests(requestId) < expected && Instant.now().isBefore(deadline)) {
            Thread.sleep(250);
        }
        assertThat(requests(requestId)).isEqualTo(expected);
    }

    private long requests(UUID requestId) {
        return jdbc.sql("SELECT count(*) FROM causal_model_review_requests WHERE request_id = :id")
                .param("id", requestId)
                .query(Long.class)
                .single();
    }
}
