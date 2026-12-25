package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class CausalBenchmarkMentionSnapshotReaderIT {
    @Autowired
    private JdbcClient db;

    @Test
    void preparationQueryMatchesTheMigratedPostgresSchemaWithoutProviderCalls() {
        var snapshot = CausalBenchmarkMentionSnapshotReader.read(db, List.of(UUID.randomUUID()));

        assertThat(snapshot).isEqualTo(new CausalBenchmarkPreparationGate.MentionReadiness(0, 0, 0, 0, 0, 0, 0));
    }
}
