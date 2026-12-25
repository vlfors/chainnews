package dev.vlfors.chainnews;

import dev.vlfors.chainnews.graph.internal.adapter.messaging.KafkaReplayProgress;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Replay target and remaining lag against a real broker, with an isolated topic and consumer group. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class GraphReplayProgressIT {
    @Autowired
    KafkaAdmin kafkaAdmin;

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Test
    void targetIsEndOffsetsAndRemainingFollowsCommittedGroupOffsets() throws Exception {
        var topic = "graph-replay-it-" + UUID.randomUUID();
        var group = "graph-replay-it-" + UUID.randomUUID();
        try (var admin = admin()) {
            admin.createTopics(List.of(new NewTopic(topic, 2, (short) 1))).all().get(30, TimeUnit.SECONDS);
        }
        for (int index = 0; index < 3; index++)
            kafka.send(topic, 0, "k", "m" + index).get(30, TimeUnit.SECONDS);
        kafka.send(topic, 1, "k", "m").get(30, TimeUnit.SECONDS);
        var progress = new KafkaReplayProgress(
                this::admin, group, List.of(topic, "graph-replay-it-absent"), Duration.ofSeconds(30));

        var target = progress.capture();

        assertThat(target.positions()).isEqualTo(Map.of(topic + "/0", 3L, topic + "/1", 1L));
        assertThat(progress.remaining(target)).isEqualTo(4);
        commit(group, Map.of(new TopicPartition(topic, 0), 2L, new TopicPartition(topic, 1), 1L));
        assertThat(progress.remaining(target)).isEqualTo(1);

        kafka.send(topic, 0, "k", "after target").get(30, TimeUnit.SECONDS);
        commit(group, Map.of(new TopicPartition(topic, 0), 3L));
        assertThat(progress.remaining(target))
                .as("messages after the target are ordinary lag")
                .isZero();
        assertThat(progress.lagByTopic())
                .as("current lag per configured topic, absent topics report 0")
                .isEqualTo(Map.of(topic, 1L, "graph-replay-it-absent", 0L));
    }

    @Test
    void absentTopicsHaveNothingToReplay() {
        var progress = new KafkaReplayProgress(
                this::admin,
                "graph-replay-it-" + UUID.randomUUID(),
                List.of("graph-replay-it-absent-" + UUID.randomUUID()),
                Duration.ofSeconds(30));

        var target = progress.capture();

        assertThat(target.positions()).isEmpty();
        assertThat(progress.remaining(target)).isZero();
        assertThat(progress.lagByTopic())
                .hasSize(1)
                .allSatisfy((topic, lag) -> assertThat(lag).isZero());
    }

    private Admin admin() {
        return Admin.create(kafkaAdmin.getConfigurationProperties());
    }

    private void commit(String group, Map<TopicPartition, Long> offsets) throws Exception {
        try (var admin = admin()) {
            var request = new HashMap<TopicPartition, OffsetAndMetadata>();
            offsets.forEach((partition, offset) -> request.put(partition, new OffsetAndMetadata(offset)));
            admin.alterConsumerGroupOffsets(group, request).all().get(30, TimeUnit.SECONDS);
        }
    }
}
