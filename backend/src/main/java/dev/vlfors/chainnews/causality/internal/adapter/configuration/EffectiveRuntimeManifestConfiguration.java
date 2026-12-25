package dev.vlfors.chainnews.causality.internal.adapter.configuration;

import dev.vlfors.chainnews.causality.runtimemanifest.EffectiveRuntimeManifest;
import dev.vlfors.chainnews.causality.runtimemanifest.EffectiveRuntimeManifestReader;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.math.BigDecimal;
import java.util.Map;

/** Captures the post-Flyway deployment state and enforces release compatibility before paid publication. */
@Configuration(proxyBeanMethods = false)
class EffectiveRuntimeManifestConfiguration {
    @Bean
    EffectiveRuntimeManifestReader effectiveRuntimeManifestReader(Environment environment, JdbcClient jdbc) {
        return new EffectiveRuntimeManifestReader() {
            private volatile EffectiveRuntimeManifest cached;

            @Override
            public EffectiveRuntimeManifest current() {
                var result = cached;
                if (result == null) {
                    synchronized (this) {
                        result = cached;
                        if (result == null) {
                            var flyway =
                                    jdbc.sql("""
                                    SELECT version FROM flyway_schema_history
                                    WHERE success = TRUE AND version IS NOT NULL
                                    ORDER BY installed_rank DESC LIMIT 1
                                    """).query(String.class).optional().orElse("NONE");
                            result = EffectiveRuntimeManifestEnvironment.capture(
                                    environment, Map.of("flywaySchemaVersion", flyway));
                            cached = result;
                        }
                    }
                }
                return result;
            }
        };
    }

    @Bean
    SmartInitializingSingleton effectiveRuntimeProductionGate(
            EffectiveRuntimeManifestReader manifests, Environment environment) {
        return () -> {
            var releaseGate = environment.getProperty("chainnews.runtime.release-gate-enabled", Boolean.class, false);
            if (!releaseGate) return;

            var manifest = manifests.current();
            manifest.requireCompatibleFingerprint(
                    environment.getProperty("chainnews.runtime.tested-profile-fingerprint", ""));
            requireCostData(manifest);
        };
    }

    private static void requireCostData(EffectiveRuntimeManifest manifest) {
        var values = section(manifest, "budgetsAndPrices");
        if (blank(values.get("adjudicationDailyUsd"))
                || nonPositive(values.get("terraInputPerMillionUsd"))
                || nonPositive(values.get("terraOutputPerMillionUsd"))
                || nonPositive(values.get("solInputPerMillionUsd"))
                || nonPositive(values.get("solOutputPerMillionUsd"))) {
            throw new IllegalStateException("production gate requires adjudication budget and Terra/Sol cost data");
        }
        if (!blank(values.get("analysisDailyUsd"))
                && (nonPositive(values.get("lunaInputPerMillionUsd"))
                        || nonPositive(values.get("lunaOutputPerMillionUsd")))) {
            throw new IllegalStateException(
                    "production gate requires Luna cost data for the configured analysis budget");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(EffectiveRuntimeManifest manifest, String name) {
        return (Map<String, Object>) manifest.effective().get(name);
    }

    private static boolean blank(Object value) {
        return value == null || String.valueOf(value).isBlank();
    }

    private static boolean nonPositive(Object value) {
        try {
            return new BigDecimal(String.valueOf(value)).signum() <= 0;
        } catch (NumberFormatException failure) {
            return true;
        }
    }
}
