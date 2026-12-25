package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathRequest;
import dev.vlfors.chainnews.causality.internal.application.port.CausalPathWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.MechanismLegReviewer;
import dev.vlfors.chainnews.causality.internal.application.port.MechanismPathNominator;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Scripted/live benchmark boundary; production orchestration remains the owner of all workflow state. */
final class CausalBenchmarkPathAdapters implements MechanismPathNominator, MechanismLegReviewer {
    private final Map<String, List<CausalPathWorkStore.PathAlternative>> plans = new ConcurrentHashMap<>();
    private final Map<String, CausalPathWorkStore.LegVerdict> verdicts = new ConcurrentHashMap<>();

    void register(
            CausalPathRequest request,
            CausalPathWorkStore.PathAlternative alternative,
            Map<String, CausalPathWorkStore.LegVerdict> legVerdicts) {
        plans.put(key(request), List.of(alternative));
        verdicts.putAll(legVerdicts);
    }

    @Override
    public List<CausalPathWorkStore.PathAlternative> nominate(CausalPathRequest request) {
        return plans.getOrDefault(key(request), List.of());
    }

    @Override
    public Result review(CausalPathWorkStore.Leg leg) {
        var verdict = verdicts.get(leg.materialFingerprint());
        return verdict == null ? new Result.Pending("BENCHMARK_VERDICT_NOT_REGISTERED") : new Result.Completed(verdict);
    }

    private static String key(CausalPathRequest request) {
        return request.source().eventId() + ">" + request.target().eventId() + "|" + request.materialFingerprint();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Configuration {
        @Bean
        @Primary
        CausalBenchmarkPathAdapters causalBenchmarkPathAdapters() {
            return new CausalBenchmarkPathAdapters();
        }
    }
}
