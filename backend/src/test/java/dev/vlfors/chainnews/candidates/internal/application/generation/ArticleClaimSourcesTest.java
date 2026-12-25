package dev.vlfors.chainnews.candidates.internal.application.generation;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateClaimLinkStore.ClaimSource;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateRankingPolicy;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateTypePolicy;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CommonEntityPolicy;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEntityRole;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ArticleClaimSourcesTest {

    private final CandidateRankingPolicy ranking = new CandidateRankingPolicy(
            new CandidateRankingPolicy.Settings(
                    Duration.ofDays(30),
                    CandidateEventFacts.TimeGranularity.MONTH,
                    Duration.ofDays(180),
                    .35,
                    .45,
                    .20,
                    .25),
            new CandidateTypePolicy(),
            new CommonEntityPolicy());

    @Test
    void appliesOnlyConsistencyLifecycleAndTheSeparateLimit() {
        var target = event(
                1,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                "2026-06-03T00:00:00Z");
        var far = event(
                2,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                "2025-01-01T00:00:00Z");
        var inconsistent = event(
                3,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.INCONSISTENT,
                "2026-06-01T00:00:00Z");
        var unknown = event(
                4,
                CandidateEventFacts.LifecycleStatus.UNKNOWN,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                "2026-06-01T00:00:00Z");
        var overLimit = event(
                5,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                "2026-06-01T00:00:00Z");
        var searched = event(
                6,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                "2026-06-01T00:00:00Z");
        var facts = Map.of(
                far.eventId(),
                far,
                inconsistent.eventId(),
                inconsistent,
                unknown.eventId(),
                unknown,
                overLimit.eventId(),
                overLimit,
                searched.eventId(),
                searched);
        var sources = List.of(
                claim(searched),
                claim(far),
                claim(inconsistent),
                claim(unknown),
                claim(overLimit),
                claim(new UUID(0, 99)));

        var selection = ArticleClaimSources.select(
                target, sources, Set.of(searched.eventId()), 1, 1, id -> Optional.ofNullable(facts.get(id)), ranking);

        assertThat(selection.combined()).containsOnlyKeys(searched.eventId());
        assertThat(selection.claimOnly()).singleElement().satisfies(pair -> {
            assertThat(pair.source()).isEqualTo(far);
            assertThat(pair.signals().score()).isZero();
            assertThat(pair.signals().reasonCodes()).containsExactly("ARTICLE_CLAIM", "OUTSIDE_TIME_WINDOW");
        });
        assertThat(selection.ineligible())
                .isEqualTo(Map.of(
                        "CLAIM_INCONSISTENT_EVENT",
                        1L,
                        "CLAIM_UNKNOWN_LIFECYCLE",
                        1L,
                        "CLAIM_LIMIT",
                        1L,
                        "CLAIM_SOURCE_FACTS_MISSING",
                        1L));
        assertThat(selection.fingerprint()).isPresent();
    }

    @Test
    void probableDuplicateClaimSourceIsRejected() {
        var investor = new UUID(2, 1);
        var target = withEntity(1, "2026-06-03T00:00:00Z", investor);
        var restatement = withEntity(2, "2026-06-03T00:00:00Z", investor);
        var other = withEntity(3, "2026-06-01T00:00:00Z", new UUID(2, 2));

        var selection = ArticleClaimSources.select(
                target,
                List.of(claim(restatement), claim(other)),
                Set.of(),
                10,
                10,
                id -> Optional.ofNullable(Map.of(restatement.eventId(), restatement, other.eventId(), other)
                        .get(id)),
                ranking);

        assertThat(selection.claimOnly())
                .extracting(pair -> pair.source().eventId())
                .containsExactly(other.eventId());
        assertThat(selection.ineligible()).isEqualTo(Map.of("CLAIM_PROBABLE_DUPLICATE", 1L));
    }

    private static CandidateEventFacts withEntity(long id, String start, UUID entity) {
        var begin = Instant.parse(start);
        return new CandidateEventFacts(
                new UUID(0, id),
                1,
                1,
                1,
                CandidateEventType.FUNDING,
                begin,
                begin.plus(Duration.ofDays(1)),
                CandidateEventFacts.TimeGranularity.DAY,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of(new CandidateEventFacts.EntityFact(
                        entity, "ab".repeat(32), 1, CandidateEntityRole.INVESTOR, false)));
    }

    @Test
    void impliedClaimsAreFlaggedAndCountedAgainstTheirOwnLimit() {
        var target = event(
                1,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                "2026-06-03T00:00:00Z");
        var explicit = event(
                2,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                "2026-06-01T00:00:00Z");
        var implied = event(
                3,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                "2026-06-02T00:00:00Z");
        var secondImplied = event(
                4,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                "2026-06-02T00:00:00Z");
        var facts = Map.of(
                explicit.eventId(), explicit, implied.eventId(), implied, secondImplied.eventId(), secondImplied);
        var sources = List.of(claim(explicit), impliedClaim(implied), impliedClaim(secondImplied));

        var selection = ArticleClaimSources.select(
                target, sources, Set.of(), 1, 1, id -> Optional.ofNullable(facts.get(id)), ranking);

        assertThat(selection.claimOnly())
                .extracting(pair -> pair.source().eventId())
                .containsExactly(explicit.eventId(), implied.eventId());
        assertThat(selection.claimOnly().get(0).signals().reasonCodes()).doesNotContain("IMPLIED_CLAIM");
        assertThat(selection.claimOnly().get(1).signals().reasonCodes()).startsWith("ARTICLE_CLAIM", "IMPLIED_CLAIM");
        assertThat(selection.ineligible()).isEqualTo(Map.of("IMPLIED_CLAIM_LIMIT", 1L));
        var asExplicit = ArticleClaimSources.select(
                target,
                List.of(claim(explicit), claim(implied)),
                Set.of(),
                1,
                1,
                id -> Optional.ofNullable(facts.get(id)),
                ranking);
        assertThat(asExplicit.fingerprint())
                .as("the claim kind is part of the input identity")
                .isNotEqualTo(ArticleClaimSources.select(
                                target,
                                List.of(claim(explicit), impliedClaim(implied)),
                                Set.of(),
                                1,
                                1,
                                id -> Optional.ofNullable(facts.get(id)),
                                ranking)
                        .fingerprint());
    }

    private static ClaimSource impliedClaim(CandidateEventFacts source) {
        return new ClaimSource(source.eventId(), "cd".repeat(32), 1, ClaimSource.IMPLIED);
    }

    @Test
    void noClaimsLeaveNoFingerprint() {
        var target = event(
                1,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                "2026-06-03T00:00:00Z");

        var selection =
                ArticleClaimSources.select(target, List.of(), Set.of(), 10, 10, id -> Optional.empty(), ranking);

        assertThat(selection.claimOnly()).isEmpty();
        assertThat(selection.fingerprint()).isEmpty();
    }

    private static ClaimSource claim(CandidateEventFacts source) {
        return claim(source.eventId());
    }

    private static ClaimSource claim(UUID source) {
        return new ClaimSource(source, "ab".repeat(32), 1);
    }

    private static CandidateEventFacts event(
            long id,
            CandidateEventFacts.LifecycleStatus lifecycle,
            CandidateEventFacts.ConsistencyStatus consistency,
            String start) {
        var begin = Instant.parse(start);
        return new CandidateEventFacts(
                new UUID(0, id),
                1,
                1,
                1,
                CandidateEventType.FUNDING,
                begin,
                begin.plus(Duration.ofDays(1)),
                CandidateEventFacts.TimeGranularity.DAY,
                lifecycle,
                consistency,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of(new CandidateEventFacts.EntityFact(
                        new UUID(1, id), "ab".repeat(32), 1, CandidateEntityRole.INVESTOR, false)));
    }
}
