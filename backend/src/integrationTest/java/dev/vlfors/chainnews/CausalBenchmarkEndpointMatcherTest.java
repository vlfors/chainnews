package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkEndpointMatcherTest {
    private static final UUID ARTICLE = new UUID(0, 1);
    private static final String PROVENANCE = "a".repeat(64);

    @Test
    void matchesOpenLabelByGroundedMeaningWithoutRequiringAGoldCategory() {
        var gold = new CausalBenchmarkEndpointMatcher.Gold(
                ARTICLE, Set.of("FUND_FLOW"), List.of("Ethereum ETF net outflows"));
        var open = new CausalBenchmarkEndpointMatcher.Observed(
                "M1", ARTICLE, null, "ETF_NET_OUTFLOW", "Ethereum ETFs recorded net outflows", PROVENANCE);

        var match = CausalBenchmarkEndpointMatcher.match(gold, open);

        assertThat(match.matched()).isTrue();
        assertThat(match.categoryCompatible()).isFalse();
        assertThat(match.statementCoverage()).isEqualTo(1.0);
    }

    @Test
    void rejectsSameCategoryFromAnotherSourceOrDifferentGroundedContent() {
        var gold = new CausalBenchmarkEndpointMatcher.Gold(
                ARTICLE, Set.of("FUND_FLOW"), List.of("Ethereum ETF net outflows"));
        var anotherArticle = new CausalBenchmarkEndpointMatcher.Observed(
                "E1", new UUID(0, 2), "FUND_FLOW", "FUND_FLOW", "Ethereum ETFs recorded net outflows", PROVENANCE);
        var differentContent = new CausalBenchmarkEndpointMatcher.Observed(
                "E2", ARTICLE, "FUND_FLOW", "ETF_NET_INFLOW", "Bitcoin ETFs recorded large inflows", PROVENANCE);

        assertThat(CausalBenchmarkEndpointMatcher.match(gold, anotherArticle).matched())
                .isFalse();
        assertThat(CausalBenchmarkEndpointMatcher.match(gold, differentContent).matched())
                .isFalse();
    }

    @Test
    void requiresFrozenParticipantsTimeAndEvidenceWithoutUsingCategoryAsIdentity() {
        var start = Instant.parse("2026-11-10T00:00:00Z");
        var end = Instant.parse("2026-11-10T23:59:59Z");
        var gold = new CausalBenchmarkEndpointMatcher.Gold(
                ARTICLE,
                Set.of("FUND_FLOW"),
                List.of("Ethereum ETF net outflows"),
                Set.of("Ethereum", "ETF"),
                start,
                end,
                Set.of(PROVENANCE));
        var open = new CausalBenchmarkEndpointMatcher.Observed(
                "M1",
                ARTICLE,
                null,
                "UNSEEN_FLOW_LABEL",
                "Ethereum ETFs recorded net outflows",
                PROVENANCE,
                Set.of("Ethereum", "ETF"),
                start.plusSeconds(60),
                end.minusSeconds(60));

        var match = CausalBenchmarkEndpointMatcher.match(gold, open);

        assertThat(match.matched()).isTrue();
        assertThat(match.categoryCompatible()).isFalse();
        assertThat(match.participantsCompatible()).isTrue();
        assertThat(match.timeCompatible()).isTrue();
        assertThat(match.evidenceCompatible()).isTrue();
    }

    @Test
    void rejectsAStatementMatchWithWrongParticipantTimeOrEvidence() {
        var start = Instant.parse("2026-11-10T00:00:00Z");
        var end = Instant.parse("2026-11-10T23:59:59Z");
        var gold = new CausalBenchmarkEndpointMatcher.Gold(
                ARTICLE,
                Set.of("FUND_FLOW"),
                List.of("Ethereum ETF net outflows"),
                Set.of("Ethereum"),
                start,
                end,
                Set.of(PROVENANCE));
        var wrongParticipant = new CausalBenchmarkEndpointMatcher.Observed(
                "M1",
                ARTICLE,
                "FUND_FLOW",
                "FLOW",
                "Ethereum ETFs recorded net outflows",
                PROVENANCE,
                Set.of("Bitcoin"),
                start,
                end);
        var wrongTime = new CausalBenchmarkEndpointMatcher.Observed(
                "M2",
                ARTICLE,
                "FUND_FLOW",
                "FLOW",
                "Ethereum ETFs recorded net outflows",
                PROVENANCE,
                Set.of("Ethereum"),
                end.plusSeconds(1),
                end.plusSeconds(3600));
        var wrongEvidence = new CausalBenchmarkEndpointMatcher.Observed(
                "M3",
                ARTICLE,
                "FUND_FLOW",
                "FLOW",
                "Ethereum ETFs recorded net outflows",
                "b".repeat(64),
                Set.of("Ethereum"),
                start,
                end);

        assertThat(CausalBenchmarkEndpointMatcher.match(gold, wrongParticipant).matched())
                .isFalse();
        assertThat(CausalBenchmarkEndpointMatcher.match(gold, wrongTime).matched())
                .isFalse();
        assertThat(CausalBenchmarkEndpointMatcher.match(gold, wrongEvidence).matched())
                .isFalse();
    }

    @Test
    void comparesResolvedAndOpenEndpointRepresentationsByUuid() {
        var id = UUID.randomUUID();

        assertThat(CausalBenchmarkEndpointMatcher.containsEndpoint(List.of("mention:" + id), "mention:" + id))
                .isTrue();
        assertThat(CausalBenchmarkEndpointMatcher.containsEndpoint(List.of("mention:" + id), id.toString()))
                .isTrue();
        assertThat(CausalBenchmarkEndpointMatcher.containsEndpoint(
                        List.of("mention:" + id), UUID.randomUUID().toString()))
                .isFalse();
    }
}
