package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Guards every live cost-ledger query against the current migrated schema without provider calls. */
@SpringBootTest(
        properties = {
            "chainnews.causality.enabled=false",
            "chainnews.events.extraction.enabled=false",
            "chainnews.events.embedding.enabled=false"
        })
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class CausalBenchmarkCostQueryPersistenceIT {
    @Autowired
    JdbcClient db;

    @Autowired
    Environment environment;

    @Test
    void costQueriesMatchTheMigratedSchemaAndNamedParameterTypes() {
        var benchmark = new CausalBenchmarkLiveIT();
        ReflectionTestUtils.setField(benchmark, "db", db);
        ReflectionTestUtils.setField(benchmark, "environment", environment);
        ReflectionTestUtils.setField(benchmark, "frozenPrices", Map.of());
        var finalPath = mock(CausalBenchmarkFinalPathReviewExecutor.Execution.class);
        when(finalPath.calls()).thenReturn(List.of());
        when(finalPath.results()).thenReturn(List.of());
        var startedAt = Instant.now().minusSeconds(1);

        @SuppressWarnings("unchecked")
        var report = (Map<String, Object>) ReflectionTestUtils.invokeMethod(
                benchmark,
                "benchmarkCost",
                null,
                null,
                List.of(UUID.randomUUID()),
                finalPath,
                startedAt,
                Instant.now());

        assertThat(report).doesNotContainKey("error");
        assertThat(report).containsEntry("costStatus", "VERIFIED_ZERO_EXTERNAL_CALLS");
    }
}
