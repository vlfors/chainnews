package dev.vlfors.chainnews.causality.internal.adapter.messaging;

import dev.vlfors.chainnews.candidates.targetsets.CandidatePairSignals;
import dev.vlfors.chainnews.candidates.targetsets.CandidateTargetSet;
import dev.vlfors.chainnews.candidates.targetsets.CandidateTargetSetPair;
import dev.vlfors.chainnews.causality.internal.application.analysis.CausalityContractException;
import dev.vlfors.chainnews.causality.internal.application.analysis.GroupOrigin;
import dev.vlfors.chainnews.causality.internal.application.analysis.LifecycleChange;
import dev.vlfors.chainnews.causality.internal.application.analysis.RegisterCandidateInput;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTransactions;
import dev.vlfors.chainnews.causality.internal.domain.TargetAnalysisGroup;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CausalCandidateConsumerTest {
    private final JsonMapper objectMapper = JsonMapper.builder().build();
    private final List<Object[]> calls = new ArrayList<>();
    private final CausalCandidateConsumer consumer = new CausalCandidateConsumer(register(), objectMapper);

    @Test
    void onlineManifestIsRegisteredAsTheSameGroupTheExportProduces() {
        var manifest = manifest(UUID.randomUUID());
        consumer.manifest(objectMapper.writeValueAsString(manifest));

        assertThat(calls).singleElement().satisfies(call -> {
            var group = (TargetAnalysisGroup) call[0];
            assertThat(group.targetGeneration()).isEqualTo(7);
            assertThat(group.pairs())
                    .singleElement()
                    .satisfies(pair -> assertThat(pair.lifecycleVersion()).isEqualTo(2));
            assertThat(call[1]).isEqualTo(GroupOrigin.ONLINE);
            assertThat(call[2]).isEqualTo(manifest.messageId());
            assertThat(group).isEqualTo(TargetSetMapper.map(manifest(null)));
        });
    }

    @Test
    void malformedOrForgedPayloadsArePermanentErrors() {
        var forged = objectMapper
                .writeValueAsString(manifest(UUID.randomUUID()))
                .replaceFirst("\"selectedCount\":1", "\"selectedCount\":2");
        assertThatThrownBy(() -> consumer.manifest(forged)).isInstanceOf(JacksonException.class);
        assertThatThrownBy(() -> consumer.manifest(objectMapper.writeValueAsString(manifest(null))))
                .isInstanceOf(CausalityContractException.class);
        assertThatThrownBy(() -> consumer.selected("{\"messageId\":\"" + UUID.randomUUID() + "\",\"schemaVersion\":2}"))
                .isInstanceOf(CausalityContractException.class);
    }

    @Test
    void lifecycleMessagesIgnoreUnknownFieldsAndKeepTheirType() {
        var source = UUID.randomUUID();
        var target = UUID.randomUUID();
        consumer.invalidated("""
                {"messageId":"%s","candidateId":"%s","sourceEventId":"%s","targetEventId":"%s",
                 "lifecycleVersion":3,"evaluationFingerprint":"%s","schemaVersion":1,"reason":"CONFIG_CHANGED"}
                """.formatted(UUID.randomUUID(), UUID.randomUUID(), source, target, "e".repeat(64)));
        assertThat(((LifecycleChange) calls.getFirst()[0]).type()).isEqualTo(LifecycleChange.Type.INVALIDATED);
    }

    private static CandidateTargetSet manifest(UUID messageId) {
        var pairs = List.of(new CandidateTargetSetPair(
                new UUID(0, 1),
                new UUID(0, 2),
                2,
                "e".repeat(64),
                1,
                3,
                4,
                5,
                "f".repeat(64),
                new CandidatePairSignals(0.5, 0.5, 0.5, 0.5, 1, 60, List.of("SHARED_ENTITY"))));
        return new CandidateTargetSet(
                messageId,
                new UUID(0, 9),
                7,
                1,
                new UUID(0, 3),
                6,
                2,
                1,
                "search-v1",
                1,
                "c".repeat(64),
                pairs,
                1,
                CandidateTargetSet.selectedSetFingerprint(6, 2, pairs),
                new UUID(0, 10),
                new UUID(0, 11),
                1);
    }

    private RegisterCandidateInput register() {
        var store = (CausalAnalysisStore) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {CausalAnalysisStore.class}, (proxy, method, args) -> {
                    calls.add(args);
                    return switch (method.getName()) {
                        case "registerManifest" -> CausalAnalysisStore.ManifestOutcome.REGISTERED;
                        case "registerLifecycle" -> CausalAnalysisStore.LifecycleOutcome.APPLIED;
                        default -> null;
                    };
                });
        var telemetry = (CausalityTelemetry) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {CausalityTelemetry.class}, (proxy, method, args) -> null);
        var transactions = new CausalityTransactions() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }
        };
        return new RegisterCandidateInput(store, transactions, Instant::now, telemetry);
    }
}
