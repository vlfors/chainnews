package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathOrchestration;
import dev.vlfors.chainnews.causality.causalpaths.CausalPathRequest;
import dev.vlfors.chainnews.causality.internal.application.port.CausalPathWorkStore;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPathReader;
import org.assertj.core.api.Assertions;
import org.awaitility.Awaitility;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;

/** Adapts frozen benchmark evidence to the public production path workflow. */
final class CausalBenchmarkMediatedPathRecorder {
    private CausalBenchmarkMediatedPathRecorder() {}

    /**
     * Feeds benchmark evidence through the public production workflow. The benchmark only supplies
     * deterministic nomination/review adapters; it never writes the path ledger itself.
     */
    static List<Map<String, Object>> schedule(
            List<? extends Map<String, Object>> pairRows,
            CausalPathOrchestration workflow,
            CausalBenchmarkPathAdapters adapters,
            MediatedCausalPathReader reader,
            Instant recordedAt) {
        Objects.requireNonNull(pairRows);
        Objects.requireNonNull(workflow);
        Objects.requireNonNull(adapters);
        Objects.requireNonNull(reader);
        Objects.requireNonNull(recordedAt);
        var scheduled = new ArrayList<ScheduledPath>();
        for (var row : pairRows) {
            if (!(row.get("finalPathAudit") instanceof Map<?, ?> audit)
                    || !Boolean.TRUE.equals(audit.get("allLegsConfirmed"))) continue;
            var eventIds = uuids(audit.get("eventIds"));
            var legRows = maps(audit.get("legs"));
            if (eventIds.size() < 3 || legRows.size() != eventIds.size() - 1) continue;
            var pairId = String.valueOf(row.get("id"));
            var material = sha256("benchmark-path-request-v1|" + pairId + "|" + eventIds + "|" + legRows);
            var request = new CausalPathRequest(
                    named("benchmark-path-run|" + material),
                    new CausalPathRequest.Endpoint(eventIds.getFirst(), 1, 0),
                    new CausalPathRequest.Endpoint(eventIds.getLast(), 1, 0),
                    material,
                    named("benchmark-path-correlation|" + pairId),
                    named("benchmark-path-causation|" + material));
            var legs = new ArrayList<CausalPathWorkStore.Leg>();
            var verdicts = new LinkedHashMap<String, CausalPathWorkStore.LegVerdict>();
            for (int index = 0; index < legRows.size(); index++) {
                var legRow = legRows.get(index);
                var position = index + 1;
                var evidence = new TreeSet<String>();
                add(evidence, legRow.get("evidenceReference"));
                add(evidence, legRow.get("finalReviewId"));
                if (evidence.isEmpty()) throw new IllegalStateException("confirmed benchmark leg has no evidence");
                var legMaterial = sha256("benchmark-path-leg-v1|" + eventIds.get(index) + "|" + eventIds.get(index + 1)
                        + "|" + evidence);
                var candidateId = named("benchmark-path-candidate|" + legMaterial);
                legs.add(new CausalPathWorkStore.Leg(
                        position, eventIds.get(index), eventIds.get(index + 1), candidateId, legMaterial));
                var evidenceLevel = legRow.get("finalReviewEvidenceLevel");
                verdicts.put(
                        legMaterial,
                        new CausalPathWorkStore.LegVerdict(
                                uuidOrNamed(legRow.get("finalReviewId"), "benchmark-path-review|" + legMaterial),
                                CausalPathWorkStore.LegVerdict.Outcome.ACCEPTED,
                                evidenceLevel == null ? "SUPPORTED" : String.valueOf(evidenceLevel),
                                List.copyOf(evidence)));
            }
            var pathMaterial = sha256("benchmark-path-plan-v1|" + material + "|" + eventIds + "|" + legs);
            var alternative = new CausalPathWorkStore.PathAlternative(1, eventIds, legs, pathMaterial);
            adapters.register(request, alternative, verdicts);
            var outcome = workflow.schedule(request);
            var pathId = named("production-mediated-path-v1|" + eventIds.getFirst() + "|" + eventIds.getLast());
            scheduled.add(new ScheduledPath(pairId, pathId, legs.size(), outcome));
        }
        var result = new ArrayList<Map<String, Object>>();
        for (var item : scheduled) {
            Awaitility.await()
                    .atMost(Duration.ofMinutes(2))
                    .untilAsserted(() -> Assertions.assertThat(reader.find(item.pathId()))
                            .get()
                            .extracting(MediatedCausalPath::status)
                            .isEqualTo(MediatedCausalPath.Status.ACTIVE));
            var path = reader.find(item.pathId()).orElseThrow();
            var report = new LinkedHashMap<String, Object>();
            report.put("pairId", item.pairId());
            report.put("pathId", path.pathId());
            report.put("pathVersion", path.pathVersion());
            report.put("materialFingerprint", path.materialFingerprint());
            report.put("stepCount", item.stepCount());
            report.put("storeOutcome", item.outcome().name());
            result.add(Map.copyOf(report));
        }
        return List.copyOf(result);
    }

    private static void add(Collection<String> values, Object value) {
        if (value != null && !String.valueOf(value).isBlank()) values.add(String.valueOf(value));
    }

    private static List<UUID> uuids(Object raw) {
        if (!(raw instanceof Collection<?> values)) return List.of();
        return values.stream().map(String::valueOf).map(UUID::fromString).toList();
    }

    private static List<Map<?, ?>> maps(Object raw) {
        if (!(raw instanceof Collection<?> values)) return List.of();
        var result = new ArrayList<Map<?, ?>>();
        for (var value : values) if (value instanceof Map<?, ?> map) result.add(map);
        return List.copyOf(result);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static UUID named(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
    }

    private static UUID uuidOrNamed(Object raw, String fallback) {
        if (raw != null)
            try {
                return UUID.fromString(String.valueOf(raw));
            } catch (IllegalArgumentException ignored) {
            }
        return named(fallback);
    }

    private record ScheduledPath(
            String pairId, UUID pathId, int stepCount, CausalPathOrchestration.ScheduleOutcome outcome) {}
}
