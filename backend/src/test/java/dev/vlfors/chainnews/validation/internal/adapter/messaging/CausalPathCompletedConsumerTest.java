package dev.vlfors.chainnews.validation.internal.adapter.messaging;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathCompleted;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;
import dev.vlfors.chainnews.validation.internal.application.port.MediatedCausalPathStore;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CausalPathCompletedConsumerTest {
    @Test
    void mapsActiveAndRevokedRedeliveryToTheSinglePathLedger() {
        var saved = new ArrayList<MediatedCausalPath>();
        MediatedCausalPathStore store = path -> {
            saved.add(path);
            return MediedOutcome(saved.size());
        };
        var json = JsonMapper.builder().build();
        var consumer = new CausalPathCompletedConsumer(store, json);
        var active = message(1, CausalPathCompleted.Status.ACTIVE);
        consumer.completed(json.writeValueAsString(active));
        consumer.completed(json.writeValueAsString(active));
        consumer.completed(json.writeValueAsString(message(2, CausalPathCompleted.Status.REVOKED)));

        assertThat(saved).hasSize(3);
        assertThat(saved)
                .extracting(MediatedCausalPath::status)
                .containsExactly(
                        MediatedCausalPath.Status.ACTIVE,
                        MediatedCausalPath.Status.ACTIVE,
                        MediatedCausalPath.Status.REVOKED);
        assertThat(saved.getFirst().steps())
                .hasSize(2)
                .allSatisfy(step -> assertThat(step.evidenceIds()).isNotEmpty());
    }

    private static MediatedCausalPathStore.Outcome MediedOutcome(int count) {
        return count == 1 ? MediatedCausalPathStore.Outcome.APPLIED : MediatedCausalPathStore.Outcome.UNCHANGED;
    }

    private static CausalPathCompleted message(long version, CausalPathCompleted.Status status) {
        var source = new UUID(0, 1);
        var middle = new UUID(0, 2);
        var target = new UUID(0, 3);
        var path = new UUID(0, 4);
        return new CausalPathCompleted(
                UUID.randomUUID(),
                1,
                UUID.randomUUID(),
                path,
                version,
                source,
                target,
                status,
                "a".repeat(64),
                List.of(
                        new CausalPathCompleted.Step(
                                1, source, middle, new UUID(0, 10), new UUID(0, 20), "SUPPORTED", List.of("e1", "r1")),
                        new CausalPathCompleted.Step(
                                2, middle, target, new UUID(0, 11), new UUID(0, 21), "SUPPORTED", List.of("e2", "r2"))),
                UUID.randomUUID(),
                UUID.randomUUID(),
                Instant.parse("2026-11-28T20:00:00Z"));
    }
}
