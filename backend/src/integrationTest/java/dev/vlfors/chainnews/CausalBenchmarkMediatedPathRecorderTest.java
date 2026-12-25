package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathOrchestration;
import dev.vlfors.chainnews.causality.causalpaths.CausalPathRequest;
import dev.vlfors.chainnews.causality.internal.application.port.MechanismLegReviewer;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPathReader;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CausalBenchmarkMediatedPathRecorderTest {
    @Test
    void savesTheSelectedConfirmedChainWithoutCreatingAnEndToEndRelation() {
        var a = id(1);
        var b = id(2);
        var d = id(3);
        var rows = List.<Map<String, Object>>of(Map.of(
                "id",
                "I01",
                "finalPathAudit",
                Map.of(
                        "allLegsConfirmed", true,
                        "eventIds", List.of(a, b, d),
                        "legs", List.of(leg(a, b, "claim:ab"), leg(b, d, "review:bd")))));
        var workflow = mock(CausalPathOrchestration.class);
        var reader = mock(MediatedCausalPathReader.class);
        var adapters = new CausalBenchmarkPathAdapters();
        var pathId =
                UUID.nameUUIDFromBytes(("production-mediated-path-v1|" + a + "|" + d).getBytes(StandardCharsets.UTF_8));
        var path = MediatedCausalPath.capture(
                pathId,
                1,
                a,
                d,
                MediatedCausalPath.Mediation.MEDIATED,
                MediatedCausalPath.Status.ACTIVE,
                List.of(
                        step(1, MediatedCausalPath.SOURCE, "EVENT:" + b),
                        step(2, "EVENT:" + b, MediatedCausalPath.TARGET)),
                Instant.EPOCH);
        when(workflow.schedule(any())).thenReturn(CausalPathOrchestration.ScheduleOutcome.SCHEDULED);
        when(reader.find(pathId)).thenReturn(Optional.of(path));

        var report = CausalBenchmarkMediatedPathRecorder.schedule(rows, workflow, adapters, reader, Instant.EPOCH);

        assertThat(report).singleElement().satisfies(row -> {
            assertThat(row).containsEntry("pairId", "I01").containsEntry("stepCount", 2);
        });
        var request = ArgumentCaptor.forClass(CausalPathRequest.class);
        Mockito.verify(workflow).schedule(request.capture());
        assertThat(adapters.nominate(request.getValue())).singleElement().satisfies(alternative -> {
            assertThat(alternative.eventIds()).containsExactly(a, b, d);
            assertThat(alternative.legs())
                    .hasSize(2)
                    .allSatisfy(leg ->
                            assertThat(adapters.review(leg)).isInstanceOf(MechanismLegReviewer.Result.Completed.class));
        });
    }

    private static Map<String, Object> leg(UUID source, UUID target, String reference) {
        return Map.of(
                "causeEventId",
                source,
                "effectEventId",
                target,
                "evidenceReference",
                reference,
                "evidenceStatus",
                "CONFIRMED");
    }

    private static UUID id(int suffix) {
        return UUID.fromString("20000000-0000-0000-0000-%012d".formatted(suffix));
    }

    private static MediatedCausalPath.Step step(int position, String cause, String effect) {
        return new MediatedCausalPath.Step(
                position,
                cause,
                effect,
                MediatedCausalPath.Proposition.capture("CAUSES_OR_CONTRIBUTES_TO", "POSITIVE", "ASSERTED", "test"),
                List.of("evidence:" + position),
                MediatedCausalPath.Basis.CASE_EVIDENCE);
    }
}
