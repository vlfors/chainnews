package dev.vlfors.chainnews.graph.internal.adapter.messaging;

import dev.vlfors.chainnews.graph.internal.application.port.ReplayProgress;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.common.TopicPartition;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Replay position of the graph consumer group. The target is the end offset of every partition of
 * the graph input topics; the group has caught up once its committed offsets reach it. A topic that
 * does not exist yet has nothing to replay.
 */
public final class KafkaReplayProgress implements ReplayProgress {
    private final Supplier<Admin> admins;
    private final String groupId;
    private final List<String> topics;
    private final Duration timeout;

    public KafkaReplayProgress(Supplier<Admin> admins, String groupId, List<String> topics, Duration timeout) {
        this.admins = admins;
        this.groupId = groupId;
        this.topics = List.copyOf(topics);
        this.timeout = timeout;
    }

    @Override
    public ReplayTarget capture() {
        try (var admin = admins.get()) {
            var existing = admin.listTopics().names().get(timeout.toMillis(), TimeUnit.MILLISECONDS).stream()
                    .filter(topics::contains)
                    .toList();
            if (existing.isEmpty()) return new ReplayTarget(Map.of());
            var request = new HashMap<TopicPartition, OffsetSpec>();
            admin.describeTopics(existing)
                    .allTopicNames()
                    .get(timeout.toMillis(), TimeUnit.MILLISECONDS)
                    .forEach((topic, description) -> description
                            .partitions()
                            .forEach(partition -> request.put(
                                    new TopicPartition(topic, partition.partition()), OffsetSpec.latest())));
            var positions = new HashMap<String, Long>();
            admin.listOffsets(request)
                    .all()
                    .get(timeout.toMillis(), TimeUnit.MILLISECONDS)
                    .forEach((partition, offset) -> positions.put(key(partition), offset.offset()));
            return new ReplayTarget(positions);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while capturing replay target", interrupted);
        } catch (ExecutionException | TimeoutException failure) {
            throw new IllegalStateException("cannot capture graph replay target", failure);
        }
    }

    @Override
    public long remaining(ReplayTarget target) {
        return behind(target).values().stream().mapToLong(Long::longValue).sum();
    }

    /**
     * Current consumer lag per configured topic (end offset minus committed offset); topics that do
     * not exist yet report 0. The key set is the bounded configured topic list.
     */
    public Map<String, Long> lagByTopic() {
        var lag = new TreeMap<String, Long>();
        topics.forEach(topic -> lag.put(topic, 0L));
        behind(capture()).forEach((key, behind) -> lag.merge(partition(key).topic(), behind, Long::sum));
        return lag;
    }

    private Map<String, Long> behind(ReplayTarget target) {
        if (target.positions().isEmpty()) return Map.of();
        try (var admin = admins.get()) {
            var committed = admin.listConsumerGroupOffsets(groupId)
                    .partitionsToOffsetAndMetadata()
                    .get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            var behind = new HashMap<String, Long>();
            for (var entry : target.positions().entrySet()) {
                var position = committed.get(partition(entry.getKey()));
                long consumed = position == null ? 0 : position.offset();
                behind.put(entry.getKey(), Math.max(0, entry.getValue() - consumed));
            }
            return behind;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while reading replay progress", interrupted);
        } catch (ExecutionException | TimeoutException failure) {
            throw new IllegalStateException("cannot read graph replay progress", failure);
        }
    }

    static String key(TopicPartition partition) {
        return partition.topic() + "/" + partition.partition();
    }

    static TopicPartition partition(String key) {
        var separator = key.lastIndexOf('/');
        return new TopicPartition(key.substring(0, separator), Integer.parseInt(key.substring(separator + 1)));
    }
}
