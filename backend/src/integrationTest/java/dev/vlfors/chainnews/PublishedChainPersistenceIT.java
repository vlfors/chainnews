package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathCompleted;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;
import dev.vlfors.chainnews.validation.acceptedrelations.PublishedChainReader;
import dev.vlfors.chainnews.validation.internal.application.port.MediatedCausalPathStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static dev.vlfors.chainnews.validation.acceptedrelations.PublishedChainReader.ParticipationRole.INTERMEDIATE;
import static dev.vlfors.chainnews.validation.internal.application.port.MediatedCausalPathStore.Outcome.APPLIED;
import static dev.vlfors.chainnews.validation.internal.application.port.MediatedCausalPathStore.Outcome.UNCHANGED;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "chainnews.validation.mediated-paths-enabled=true")
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@Transactional
class PublishedChainPersistenceIT {
    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JdbcTemplate template;

    @Autowired
    private MediatedCausalPathStore paths;

    @Autowired
    private PublishedChainReader reader;

    @Test
    void publishesOnlyAfterExactLegApprovalAndHidesReplacementOnRevocation() throws IOException {
        template.execute(new ClassPathResource("public-chain-fixture.sql").getContentAsString(StandardCharsets.UTF_8));
        var chainId = id(900);
        var firstPath = path(chainId, 1, id(2));
        var steps = List.of(leg(1, 1, 2, 1, "SUPPORTED"), leg(2, 2, 3, 2, "SUPPORTED"));

        assertThat(paths.save(firstPath)).isEqualTo(APPLIED);
        assertThat(reader.find(chainId)).isEmpty();
        assertThat(paths.saveWorkflowPath(firstPath, steps)).isEqualTo(UNCHANGED);
        assertThat(reader.find(chainId)).isEmpty();

        jdbc.sql("SELECT pg_temp.public_chain_publish_leg(2)")
                .query((row, number) -> true)
                .single();
        var published = reader.find(chainId).orElseThrow();
        assertThat(published.eventIds()).containsExactly(id(1), id(2), id(3));
        assertThat(published.evidence())
                .containsExactlyInAnyOrder(
                        new PublishedChainReader.Evidence(id(601), id(701), id(1)),
                        new PublishedChainReader.Evidence(id(602), id(702), id(2)));
        assertThat(reader.list(id(1), id(3), id(2), INTERMEDIATE, null, 10)).containsExactly(published);
        var cursor = new PublishedChainReader.Position(published.firstPublishedAt(), chainId);
        assertThat(reader.list(id(1), id(3), null, null, cursor, 10)).isEmpty();

        var reported = path(id(901), 1, id(2));
        paths.saveWorkflowPath(reported, List.of(steps.getFirst(), leg(2, 2, 3, 2, "REPORTED")));
        assertThat(reader.find(reported.pathId())).isEmpty();

        var replacement = path(chainId, 2, id(4));
        paths.saveWorkflowPath(replacement, List.of(leg(1, 1, 4, 3, "SUPPORTED"), leg(2, 4, 3, 4, "SUPPORTED")));
        var latest = reader.find(chainId).orElseThrow();
        assertThat(latest.chainVersion()).isEqualTo(2);
        assertThat(latest.firstPublishedAt()).isEqualTo(published.firstPublishedAt());
        assertThat(latest.eventIds()).containsExactly(id(1), id(4), id(3));
        assertThat(reader.list(null, null, id(2), INTERMEDIATE, null, 10)).isEmpty();
        assertThat(reader.list(null, null, id(4), INTERMEDIATE, null, 10)).containsExactly(latest);

        jdbc.sql("""
                UPDATE relation_publication_state_current SET state = 'REVOKED', state_version = 2
                WHERE hypothesis_id = :hypothesis
                """).param("hypothesis", id(104)).update();
        assertThat(reader.find(chainId)).isEmpty();
        assertThat(reader.list(null, null, id(4), INTERMEDIATE, null, 10)).isEmpty();
    }

    @Test
    void eventSearchQuotaIsPersistedAndIndependentOfChainQuota() {
        var client = UUID.randomUUID().toString().replace("-", "").getBytes(StandardCharsets.US_ASCII);
        assertThat(consumeQuota(client, "EVENTS")).isZero();
        jdbc.sql("UPDATE public_query_rate_buckets SET accounted_at = clock_timestamp() + interval '1 minute'"
                        + " WHERE client_key = :client")
                .param("client", client)
                .update();

        for (int attempt = 0; attempt < 4; attempt++) {
            assertThat(consumeQuota(client, "EVENTS")).isZero();
        }
        assertThat(consumeQuota(client, "EVENTS")).isEqualTo(2);
        assertThat(consumeQuota(client, "CHAINS")).isZero();

        jdbc.sql("UPDATE public_query_rate_buckets SET accounted_at = clock_timestamp() - interval '2 seconds'"
                        + " WHERE client_key = :client")
                .param("client", client)
                .update();
        assertThat(consumeQuota(client, "EVENTS")).isZero();
    }

    private int consumeQuota(byte[] client, String family) {
        return jdbc.sql("SELECT consume_public_query_quota(:client, :family)")
                .param("client", client)
                .param("family", family)
                .query(Integer.class)
                .single();
    }

    private static MediatedCausalPath path(UUID pathId, long version, UUID middle) {
        var proposition = MediatedCausalPath.Proposition.capture("CAUSES", "POSITIVE", "ASSERTED", "Fixture");
        var stepOne = new MediatedCausalPath.Step(
                1,
                "SOURCE",
                "EVENT:" + middle,
                proposition,
                List.of("immutable workflow reference"),
                MediatedCausalPath.Basis.CASE_EVIDENCE);
        var stepTwo = new MediatedCausalPath.Step(
                2,
                "EVENT:" + middle,
                "TARGET",
                proposition,
                List.of("immutable workflow reference"),
                MediatedCausalPath.Basis.CASE_EVIDENCE);
        return MediatedCausalPath.capture(
                pathId,
                version,
                id(1),
                id(3),
                MediatedCausalPath.Mediation.MEDIATED,
                MediatedCausalPath.Status.ACTIVE,
                List.of(stepOne, stepTwo),
                Instant.parse("2026-11-17T10:00:00Z"));
    }

    private static CausalPathCompleted.Step leg(int position, int source, int target, int leg, String level) {
        return new CausalPathCompleted.Step(
                position,
                id(source),
                id(target),
                id(200 + leg),
                id(300 + leg),
                level,
                List.of("review:" + id(300 + leg)));
    }

    private static UUID id(int value) {
        return UUID.fromString("532852f9-0a76-4897-8e0d-%012d".formatted(value));
    }
}
