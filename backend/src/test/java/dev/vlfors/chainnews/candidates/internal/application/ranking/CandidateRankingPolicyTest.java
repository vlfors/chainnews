package dev.vlfors.chainnews.candidates.internal.application.ranking;

import dev.vlfors.chainnews.candidates.internal.domain.CandidateEntityRole;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class CandidateRankingPolicyTest {
    private final CandidateRankingPolicy policy = new CandidateRankingPolicy(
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
    void occurredUsesEndExclusiveGapAndAllowsBoundary() {
        var entity = new UUID(0, 100);
        var source = facts(
                1,
                CandidateEventType.NATURAL_DISASTER,
                "2026-01-01T00:00:00Z",
                "2026-01-10T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.LOCATION,
                entity);
        var target = facts(
                2,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-02-09T00:00:00Z",
                "2026-02-10T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.LOCATION,
                entity);

        var result = policy.evaluate(source, target);

        assertThat(result.eligible()).isTrue();
        assertThat(result.signals().timeDistanceSeconds())
                .isEqualTo(Duration.ofDays(30).toSeconds());
        assertThat(result.signals().temporalProximityScore()).isZero();
    }

    @Test
    void openTypesUseTheBoundedLowScorePathAndStillRequireASharedEntity() {
        var ethereum = new UUID(0, 990);
        var unrelated = new UUID(0, 991);
        var source = unknownFacts(90, "NET_OUTFLOW", "2026-01-01T00:00:00Z", ethereum);
        var target = unknownFacts(91, "PRICE_DECLINE", "2026-01-03T00:00:00Z", ethereum);
        var noAnchor = unknownFacts(92, "PRICE_DECLINE", "2026-01-03T00:00:00Z", unrelated);

        var evaluation = policy.evaluate(source, target);

        assertThat(evaluation.eligible()).isTrue();
        assertThat(evaluation.signals().typeCompatibilityScore()).isEqualTo(CandidateRankingPolicy.UNKNOWN_TYPE_SCORE);
        assertThat(evaluation.signals().reasonCodes()).contains(CandidateRankingPolicy.UNRESOLVED_CLASSIFICATION);
        assertThat(policy.evaluate(source, noAnchor).reason()).isEqualTo("NO_SHARED_ENTITY");
    }

    /** REL-46: a publication-fallback time keeps the pair eligible but marks it, and changes the fingerprint. */
    @Test
    void publicationFallbackTimeIsMarkedOnThePair() {
        var entity = new UUID(0, 102);
        var stated = facts(
                1,
                CandidateEventType.NATURAL_DISASTER,
                "2026-01-01T00:00:00Z",
                "2026-01-08T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.LOCATION,
                entity);
        var fallback = new CandidateEventFacts(
                stated.eventId(),
                1,
                1,
                1,
                stated.eventType(),
                stated.timeStart(),
                stated.timeEndExclusive(),
                stated.timeGranularity(),
                stated.lifecycleStatus(),
                stated.consistencyStatus(),
                stated.identityStatus(),
                stated.entities(),
                CandidateEventFacts.TimeBasis.PUBLICATION_FALLBACK);
        var target = facts(
                2,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-01-09T00:00:00Z",
                "2026-01-10T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.LOCATION,
                entity);

        assertThat(policy.evaluate(stated, target).signals().reasonCodes())
                .doesNotContain(CandidateRankingPolicy.PUBLICATION_TIME);
        assertThat(policy.evaluate(fallback, target).signals().reasonCodes())
                .contains(CandidateRankingPolicy.PUBLICATION_TIME);
        assertThat(policy.evaluate(target, fallback).eligible())
                .as("order is still enforced")
                .isFalse();
        assertThat(fallback.fingerprint()).isNotEqualTo(stated.fingerprint());
        assertThat(stated.timeBasis()).isEqualTo(CandidateEventFacts.TimeBasis.STATED);
    }

    @Test
    void ongoingUsesOnsetAgeAndExpiresAfterLimit() {
        var entity = new UUID(0, 101);
        var ongoing = facts(
                1,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-01-01T00:00:00Z",
                null,
                CandidateEventFacts.LifecycleStatus.ONGOING,
                CandidateEntityRole.FACILITY,
                entity);
        var inside = facts(
                2,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-06-30T00:00:00Z",
                "2026-07-01T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.ASSET,
                entity);
        var outside = facts(
                3,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-07-01T00:00:01Z",
                "2026-07-02T00:00:01Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.ASSET,
                entity);

        assertThat(policy.evaluate(ongoing, inside).eligible()).isTrue();
        assertThat(policy.evaluate(ongoing, outside).reason()).isEqualTo("OUTSIDE_TIME_WINDOW");
    }

    @Test
    void commonLocationKeepsPositiveButLowerOverlap() {
        var shared = new UUID(0, 110);
        var regularSource = facts(
                1,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.ASSET,
                shared);
        var commonSource = facts(
                3,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.LOCATION,
                shared);
        var target = facts(
                2,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-01-03T00:00:00Z",
                "2026-01-04T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.ASSET,
                shared,
                new UUID(0, 111));

        var regular = policy.evaluate(regularSource, target).signals().entityOverlapScore();
        var common = policy.evaluate(commonSource, target).signals().entityOverlapScore();

        assertThat(common).isPositive().isLessThan(regular);
    }

    @Test
    void portableFedFixtureIsCommonOutsideTheLocationRole() {
        var fact = new CandidateEventFacts.EntityFact(
                new UUID(0, 909),
                policyKey("ORGANIZATION", "federal reserve"),
                1,
                CandidateEntityRole.ORGANIZATION,
                false);

        assertThat(new CommonEntityPolicy().classify(fact)).isEqualTo(CommonEntityPolicy.Classification.COMMON);
    }

    @Test
    void consecutiveMovesOfTheSameAssetAreNotCandidates() {
        var bitcoin = new UUID(0, 401);
        var rose = facts(
                1,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.ASSET,
                bitcoin);
        var fell = facts(
                2,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-01-03T00:00:00Z",
                "2026-01-04T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.ASSET,
                bitcoin);

        assertThat(policy.evaluate(rose, fell).reason()).isEqualTo("SAME_ASSET_ONLY");
        assertThat(policy.rank(fell, List.of(rose))).isEmpty();
    }

    @Test
    void sameAssetRuleKeepsPairsWithAnotherAssetAnotherSharedRoleOrAnotherType() {
        var bitcoin = new UUID(0, 411);
        var ether = new UUID(0, 412);
        var exchange = new UUID(0, 413);
        var target = facts(
                2,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-01-03T00:00:00Z",
                "2026-01-04T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.ASSET,
                bitcoin);
        var twoAssets = facts(
                1,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.ASSET,
                bitcoin,
                ether);
        var sharedCompany = facts(
                3,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.COMPANY,
                bitcoin);
        var outage = facts(
                4,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.FACILITY,
                exchange,
                bitcoin);

        assertThat(policy.evaluate(twoAssets, target).eligible())
                .as("source prices another asset too")
                .isTrue();
        assertThat(policy.evaluate(sharedCompany, target).eligible())
                .as("shared entity is not the asset in both")
                .isTrue();
        assertThat(policy.evaluate(outage, target).eligible())
                .as("only MARKET_MOVEMENT pairs")
                .isTrue();
    }

    @Test
    void entityPolicyVersionAndContentNameTheSameAssetRule() {
        assertThat(CommonEntityPolicy.VERSION).isEqualTo("candidate-entity-policy-v6");
        assertThat(new CommonEntityPolicy().canonicalContent())
                .startsWith("candidate-entity-policy-v6|rule=MARKET_MOVEMENT_SAME_ASSET_SET"
                        + "|rule=SAME_TYPE_SAME_CONFIRMED_ENTITY_ROLES:PT168H|rule=ANCHOR_GROUP_BRIDGE_COMMON_WEIGHT");
    }

    @Test
    void restatementOfTheSameEventIsAProbableDuplicateInEitherDirection() {
        var nvidia = new UUID(0, 501);
        var original = facts(
                1,
                CandidateEventType.FINANCIAL_RESULTS,
                "2026-10-22T00:00:00Z",
                "2026-10-23T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.COMPANY,
                nvidia);
        var restated = facts(
                2,
                CandidateEventType.FINANCIAL_RESULTS,
                "2026-10-23T00:00:00Z",
                "2026-10-24T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.COMPANY,
                nvidia);

        var evaluation = policy.evaluate(original, restated);

        assertThat(evaluation.eligible()).isFalse();
        assertThat(evaluation.reason()).isEqualTo(CandidateRankingPolicy.PROBABLE_DUPLICATE);
        assertThat(policy.probableDuplicate(restated, original)).isTrue();
    }

    @Test
    void duplicateRuleKeepsOtherTypesOtherEntitySetsAndEventsFurtherApart() {
        var nvidia = new UUID(0, 511);
        var bank = new UUID(0, 512);
        var results = facts(
                1,
                CandidateEventType.FINANCIAL_RESULTS,
                "2026-10-22T00:00:00Z",
                "2026-10-23T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.COMPANY,
                nvidia);
        var stockMove = facts(
                2,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-10-23T00:00:00Z",
                "2026-10-24T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.ASSET,
                nvidia);
        var upgrade = facts(
                3,
                CandidateEventType.ANALYST_ACTION,
                "2026-10-20T00:00:00Z",
                "2026-10-21T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.COMPANY,
                nvidia,
                bank);
        var secondUpgrade = facts(
                4,
                CandidateEventType.ANALYST_ACTION,
                "2026-10-21T00:00:00Z",
                "2026-10-22T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.COMPANY,
                nvidia);
        var nextQuarter = facts(
                5,
                CandidateEventType.FINANCIAL_RESULTS,
                "2026-11-02T00:00:00Z",
                "2026-11-03T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.COMPANY,
                nvidia);

        assertThat(policy.probableDuplicate(results, stockMove))
                .as("different type")
                .isFalse();
        assertThat(policy.probableDuplicate(upgrade, secondUpgrade))
                .as("different entity sets")
                .isFalse();
        assertThat(policy.probableDuplicate(results, nextQuarter))
                .as("11 days apart")
                .isFalse();
        assertThat(policy.evaluate(results, stockMove).eligible()).isTrue();
    }

    @Test
    void referenceChainKeepsEveryAdjacentPairAndRankingIsStable() {
        var taiwan = new UUID(0, 201);
        var fab = new UUID(0, 202);
        var chips = new UUID(0, 203);
        var flood = facts(
                1,
                CandidateEventType.NATURAL_DISASTER,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.LOCATION,
                taiwan);
        var outage = facts(
                2,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-01-02T00:00:00Z",
                "2026-01-03T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.LOCATION,
                taiwan,
                fab);
        var chipPrice = facts(
                3,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-01-04T00:00:00Z",
                "2026-01-05T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.ASSET,
                fab,
                chips);
        var pcPrice = facts(
                4,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-01-06T00:00:00Z",
                "2026-01-07T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.ASSET,
                chips);

        assertThat(policy.evaluate(flood, outage).eligible()).isTrue();
        assertThat(policy.evaluate(outage, chipPrice).eligible()).isTrue();
        assertThat(policy.evaluate(chipPrice, pcPrice).eligible()).isTrue();
        assertThat(policy.rank(pcPrice, List.of(chipPrice, flood)))
                .isEqualTo(policy.rank(pcPrice, List.of(flood, chipPrice)));
    }

    @Test
    void occurredWithoutEndIsIneligibleAndOngoingWithoutEndRemainsEligible() {
        var entity = new UUID(0, 301);
        var occurred = facts(
                1,
                CandidateEventType.NATURAL_DISASTER,
                "2026-01-01T00:00:00Z",
                null,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.LOCATION,
                entity);
        var ongoing = facts(
                2,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-01-01T00:00:00Z",
                null,
                CandidateEventFacts.LifecycleStatus.ONGOING,
                CandidateEntityRole.FACILITY,
                entity);
        var target = facts(
                3,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-02-01T00:00:00Z",
                "2026-02-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.ASSET,
                entity);

        var missingEnd = policy.evaluate(occurred, target);
        assertThat(missingEnd.reason()).isEqualTo("MISSING_SOURCE_END");
        assertThat(missingEnd.signals().temporalProximityScore()).isNull();
        assertThat(missingEnd.signals().score()).isNull();
        assertThat(policy.evaluate(ongoing, target).eligible()).isTrue();
    }

    @Test
    void unknownLifecycleAndCoarseTimeAreRejectedWithoutPunishingLongEvents() {
        var entity = new UUID(0, 302);
        var unknown = facts(
                1,
                CandidateEventType.NATURAL_DISASTER,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.UNKNOWN,
                CandidateEntityRole.LOCATION,
                entity);
        var target = facts(
                2,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-01-03T00:00:00Z",
                "2026-01-04T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.FACILITY,
                entity);
        assertThat(policy.evaluate(unknown, target).reason()).isEqualTo("UNKNOWN_LIFECYCLE");

        var yearly = new CandidateEventFacts(
                new UUID(0, 11),
                1,
                1,
                1,
                CandidateEventType.NATURAL_DISASTER,
                Instant.parse("2026-01-01T00:00:00Z"),
                Instant.parse("2026-01-02T00:00:00Z"),
                CandidateEventFacts.TimeGranularity.YEAR,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of(new CandidateEventFacts.EntityFact(entity, "key", 1, CandidateEntityRole.LOCATION, false)));
        assertThat(policy.evaluate(yearly, target).reason()).isEqualTo("TIME_GRANULARITY");

        var longEvent = facts(
                3,
                CandidateEventType.NATURAL_DISASTER,
                "2020-01-01T00:00:00Z",
                "2026-01-03T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.LOCATION,
                entity);
        assertThat(policy.evaluate(longEvent, target).eligible()).isTrue();
    }

    @Test
    void provisionalAndUnknownRolesDoNotCreateOverlap() {
        var entity = new UUID(0, 303);
        var provisional = facts(
                1,
                CandidateEventType.NATURAL_DISASTER,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.LOCATION,
                entity);
        provisional = new CandidateEventFacts(
                provisional.eventId(),
                1,
                1,
                1,
                provisional.eventType(),
                provisional.timeStart(),
                provisional.timeEndExclusive(),
                provisional.timeGranularity(),
                provisional.lifecycleStatus(),
                provisional.consistencyStatus(),
                provisional.identityStatus(),
                List.of(new CandidateEventFacts.EntityFact(entity, "key", 1, CandidateEntityRole.LOCATION, true)));
        var target = facts(
                2,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-01-03T00:00:00Z",
                "2026-01-04T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.FACILITY,
                entity);
        assertThat(policy.evaluate(provisional, target).reason()).isEqualTo("NO_CANONICAL_ENTITY");

        var unknown = new CandidateEventFacts(
                new UUID(0, 12),
                1,
                1,
                1,
                CandidateEventType.NATURAL_DISASTER,
                Instant.parse("2026-01-01T00:00:00Z"),
                Instant.parse("2026-01-02T00:00:00Z"),
                CandidateEventFacts.TimeGranularity.DAY,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of(new CandidateEventFacts.EntityFact(entity, "key", 1, "NOT_A_CONTRACT_ROLE", false)));
        assertThat(policy.evaluate(unknown, target).reason()).isEqualTo("NO_CANONICAL_ENTITY");
        assertThat(unknown.entities().getFirst().recognized()).isFalse();
    }

    @Test
    void contextualProvisionalEntityDoesNotBlockCanonicalSharedAnchor() {
        var shared = new UUID(0, 313);
        // Source type differs from the target so the pair is not a probable duplicate (candidate-entity-policy-v3).
        var source = facts(
                1,
                CandidateEventType.REGULATORY_DECISION,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.AUTHORITY,
                shared);
        source = new CandidateEventFacts(
                source.eventId(),
                2,
                1,
                2,
                source.eventType(),
                source.timeStart(),
                source.timeEndExclusive(),
                source.timeGranularity(),
                source.lifecycleStatus(),
                source.consistencyStatus(),
                CandidateEventFacts.IdentityStatus.PROVISIONAL,
                List.of(
                        source.entities().getFirst(),
                        new CandidateEventFacts.EntityFact(
                                new UUID(0, 314), "unresolved-subject", 1, CandidateEntityRole.SUBJECT, true)));
        var target = facts(
                2,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-01-03T00:00:00Z",
                "2026-01-04T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.AUTHORITY,
                shared);

        assertThat(policy.evaluate(source, target).eligible()).isTrue();
    }

    @Test
    void equalScoresBreakBySourceId() {
        var entity = new UUID(0, 304);
        var laterId = new UUID(0, 22);
        var earlierId = new UUID(0, 21);
        // Not the same asset moving twice (excluded by candidate-entity-policy-v2): ties need eligible pairs.
        var later = named(
                laterId,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                CandidateEntityRole.FACILITY,
                entity);
        var earlier = named(
                earlierId,
                CandidateEventType.INFRASTRUCTURE_FAILURE,
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                CandidateEntityRole.FACILITY,
                entity);
        var target = named(
                new UUID(0, 23),
                CandidateEventType.MARKET_MOVEMENT,
                "2026-01-03T00:00:00Z",
                "2026-01-04T00:00:00Z",
                CandidateEntityRole.ASSET,
                entity);

        var ranked = policy.rank(target, List.of(later, earlier));

        assertThat(ranked)
                .extracting(CandidateRankingPolicy.RankedCandidate::sourceEventId)
                .containsExactly(earlierId, laterId);
        assertThat(ranked.get(0).signals().score())
                .isEqualTo(ranked.get(1).signals().score());
    }

    @Test
    void issuerAndItsSecurityAnchorAPairThroughTheirGroupWithACommonWeight() {
        var company = new UUID(0, 601);
        var stock = new UUID(0, 602);
        var group = "a".repeat(64);
        var results = grouped(
                1,
                CandidateEventType.FINANCIAL_RESULTS,
                "2026-10-22T00:00:00Z",
                CandidateEntityRole.COMPANY,
                company,
                group);
        var stockMove = grouped(
                2, CandidateEventType.MARKET_MOVEMENT, "2026-10-23T00:00:00Z", CandidateEntityRole.ASSET, stock, group);
        var ungroupedMove = grouped(
                3, CandidateEventType.MARKET_MOVEMENT, "2026-10-23T00:00:00Z", CandidateEntityRole.ASSET, stock, null);

        var bridged = policy.evaluate(results, stockMove);

        assertThat(bridged.eligible()).isTrue();
        assertThat(bridged.signals().reasonCodes()).containsExactly("ELIGIBLE", CandidateRankingPolicy.ANCHOR_GROUP);
        assertThat(bridged.signals().sharedEntityCount()).isEqualTo(1);
        assertThat(bridged.signals().entityOverlapScore()).isEqualTo(0.25 / 2);
        assertThat(policy.evaluate(results, ungroupedMove).reason()).isEqualTo("NO_SHARED_ENTITY");
    }

    @Test
    void sharedEntityInsideTheGroupIsNotCountedTwice() {
        var company = new UUID(0, 611);
        var group = "b".repeat(64);
        var source = grouped(
                1,
                CandidateEventType.FINANCIAL_RESULTS,
                "2026-10-22T00:00:00Z",
                CandidateEntityRole.COMPANY,
                company,
                group);
        var target = grouped(
                2,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-10-23T00:00:00Z",
                CandidateEntityRole.COMPANY,
                company,
                group);

        var evaluation = policy.evaluate(source, target);

        assertThat(evaluation.signals().reasonCodes()).containsExactly("ELIGIBLE");
        assertThat(evaluation.signals().sharedEntityCount()).isEqualTo(1);
    }

    @Test
    void hubEntityStillAnchorsButWeighsLikeACommonEntity() {
        var bitcoin = new UUID(0, 701);
        var source = facts(
                1,
                CandidateEventType.FUND_FLOW,
                "2026-10-22T00:00:00Z",
                "2026-10-23T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.ASSET,
                bitcoin);
        var target = facts(
                2,
                CandidateEventType.MARKET_MOVEMENT,
                "2026-10-23T00:00:00Z",
                "2026-10-24T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.ASSET,
                bitcoin);

        var regular = policy.evaluate(source, target);
        var hub = policy.evaluate(source, target, Set.of(bitcoin));

        assertThat(hub.eligible()).as("a hub is weighted, not excluded").isTrue();
        assertThat(hub.signals().entityOverlapScore())
                .isEqualTo(regular.signals().entityOverlapScore());
        assertThat(hub.signals().score()).isEqualTo(regular.signals().score());
        var other = new UUID(0, 702);
        var mixedSource = facts(
                3,
                CandidateEventType.FUND_FLOW,
                "2026-10-22T00:00:00Z",
                "2026-10-23T00:00:00Z",
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEntityRole.ASSET,
                bitcoin,
                other);
        assertThat(policy.evaluate(mixedSource, target, Set.of(bitcoin))
                        .signals()
                        .entityOverlapScore())
                .as("a shared hub counts less against an unshared regular entity")
                .isLessThan(policy.evaluate(mixedSource, target).signals().entityOverlapScore());
    }

    @Test
    void provisionalAnchorsAreOffByDefaultAndWhenOnAnchorWithAReducedWeightExceptGenericWords() {
        var startup = new UUID(0, 801);
        var anchored = new CandidateRankingPolicy(
                new CandidateRankingPolicy.Settings(
                        Duration.ofDays(30),
                        CandidateEventFacts.TimeGranularity.MONTH,
                        Duration.ofDays(180),
                        .35,
                        .45,
                        .20,
                        .25,
                        true),
                new CandidateTypePolicy(),
                new CommonEntityPolicy());
        var source = provisional(
                1,
                CandidateEventType.LEADERSHIP_CHANGE,
                "2026-10-20T00:00:00Z",
                startup,
                policyKey("ORGANIZATION", "acme robotics"));
        var target = provisional(
                2,
                CandidateEventType.FINANCIAL_RESULTS,
                "2026-10-22T00:00:00Z",
                startup,
                policyKey("ORGANIZATION", "acme robotics"));
        var generic = new UUID(0, 802);
        var genericSource = provisional(
                3,
                CandidateEventType.LEADERSHIP_CHANGE,
                "2026-10-20T00:00:00Z",
                generic,
                policyKey("ORGANIZATION", "the company"));
        var genericTarget = provisional(
                4,
                CandidateEventType.FINANCIAL_RESULTS,
                "2026-10-22T00:00:00Z",
                generic,
                policyKey("ORGANIZATION", "the company"));
        var pronoun = new UUID(0, 803);
        var pronounSource = provisional(
                5,
                CandidateEventType.LEADERSHIP_CHANGE,
                "2026-10-20T00:00:00Z",
                pronoun,
                policyKey("ORGANIZATION", "he"));
        var pronounTarget = provisional(
                6,
                CandidateEventType.FINANCIAL_RESULTS,
                "2026-10-22T00:00:00Z",
                pronoun,
                policyKey("ORGANIZATION", "he"));

        assertThat(policy.evaluate(source, target).reason()).as("flag off").isEqualTo("NO_CANONICAL_ENTITY");
        var evaluation = anchored.evaluate(source, target);
        assertThat(evaluation.eligible()).isTrue();
        assertThat(evaluation.signals().reasonCodes())
                .containsExactly("ELIGIBLE", CandidateRankingPolicy.PROVISIONAL_ANCHOR);
        assertThat(evaluation.signals().entityOverlapScore()).isEqualTo(1.0);
        assertThat(anchored.evaluate(genericSource, genericTarget).reason())
                .as("generic word never anchors")
                .isEqualTo("NO_CANONICAL_ENTITY");
        assertThat(anchored.evaluate(pronounSource, pronounTarget).reason())
                .as("a pronoun never anchors")
                .isEqualTo("NO_CANONICAL_ENTITY");
        assertThat(new CommonEntityPolicy()
                        .anchorableProvisional(genericSource.entities().getFirst()))
                .isFalse();
        assertThat(new CommonEntityPolicy()
                        .anchorableProvisional(pronounSource.entities().getFirst()))
                .isFalse();
        assertThat(new CommonEntityPolicy()
                        .anchorableProvisional(source.entities().getFirst()))
                .isTrue();
    }

    private static CandidateEventFacts provisional(
            long id, CandidateEventType type, String start, UUID entity, String key) {
        var begin = Instant.parse(start);
        return new CandidateEventFacts(
                new UUID(0, id),
                1,
                1,
                1,
                type,
                begin,
                begin.plus(Duration.ofDays(1)),
                CandidateEventFacts.TimeGranularity.DAY,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.PROVISIONAL,
                List.of(new CandidateEventFacts.EntityFact(entity, key, 1, "COMPANY", true)));
    }

    private static CandidateEventFacts unknownFacts(long id, String rawType, String start, UUID entity) {
        var begin = Instant.parse(start);
        return new CandidateEventFacts(
                new UUID(0, id),
                1,
                1,
                1,
                null,
                begin,
                begin.plus(Duration.ofDays(1)),
                CandidateEventFacts.TimeGranularity.DAY,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.PROVISIONAL,
                List.of(new CandidateEventFacts.EntityFact(
                        entity, "key-" + entity, 1, CandidateEntityRole.ASSET, false)),
                CandidateEventFacts.TimeBasis.STATED,
                null,
                rawType,
                "UNCLASSIFIED",
                1);
    }

    private static CandidateEventFacts grouped(
            long id, CandidateEventType type, String start, CandidateEntityRole role, UUID entity, String group) {
        var begin = Instant.parse(start);
        return new CandidateEventFacts(
                new UUID(0, id),
                1,
                1,
                1,
                type,
                begin,
                begin.plus(Duration.ofDays(1)),
                CandidateEventFacts.TimeGranularity.DAY,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of(new CandidateEventFacts.EntityFact(entity, "key-" + entity, 1, role.name(), false, group)));
    }

    private static String policyKey(String type, String normalizedName) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256")
                            .digest((type + "\0" + normalizedName).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static CandidateEventFacts named(
            UUID id, CandidateEventType type, String start, String end, CandidateEntityRole role, UUID entity) {
        return new CandidateEventFacts(
                id,
                1,
                1,
                1,
                type,
                Instant.parse(start),
                Instant.parse(end),
                CandidateEventFacts.TimeGranularity.DAY,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of(new CandidateEventFacts.EntityFact(entity, "key-" + entity, 1, role, false)));
    }

    private static CandidateEventFacts facts(
            long id,
            CandidateEventType type,
            String start,
            String end,
            CandidateEventFacts.LifecycleStatus lifecycle,
            CandidateEntityRole firstRole,
            UUID... ids) {
        return new CandidateEventFacts(
                new UUID(0, id),
                1,
                1,
                1,
                type,
                Instant.parse(start),
                end == null ? null : Instant.parse(end),
                CandidateEventFacts.TimeGranularity.DAY,
                lifecycle,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                IntStream.range(0, ids.length)
                        .mapToObj(index -> new CandidateEventFacts.EntityFact(
                                ids[index],
                                "key-" + ids[index],
                                1,
                                index == 0 ? firstRole : CandidateEntityRole.ASSET,
                                false))
                        .toList());
    }
}
