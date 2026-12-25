package dev.vlfors.chainnews.candidates.internal.application.generation;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateClaimLinkStore.ClaimSource;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateRankingPolicy;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateSignals;
import dev.vlfors.chainnews.candidates.internal.domain.Fingerprint;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Pure selection of article-claim sources for one target (stage 6, section 8.2). Only consistency,
 * a known lifecycle, {@code source != target} and the probable-duplicate rule apply; shared entity,
 * type policy, time window and the pool do not. Provisional identities are admitted and flagged (D1).
 * IMPLIED links (passed when enabled, D3 revised by REL-26) are flagged {@code IMPLIED_CLAIM} and have
 * their own limit. Signals are still computed for the audit: the search signals when the pair is
 * search-eligible, zero signals with the search's ineligibility reason otherwise.
 */
final class ArticleClaimSources {
    static final String REASON = "ARTICLE_CLAIM";
    static final String PROVISIONAL_IDENTITY = "PROVISIONAL_IDENTITY";
    static final String IMPLIED_CLAIM = "IMPLIED_CLAIM";

    private ArticleClaimSources() {}

    static Selection select(
            CandidateEventFacts target,
            List<ClaimSource> sources,
            Set<UUID> searchSelected,
            int limit,
            int impliedLimit,
            Function<UUID, Optional<CandidateEventFacts>> facts,
            CandidateRankingPolicy ranking) {
        var combined = new LinkedHashMap<UUID, ClaimSource>();
        var claimOnly = new ArrayList<Pair>();
        var explicitCount = 0;
        var impliedCount = 0;
        var ineligible = new TreeMap<String, Long>();
        var inputs = new ArrayList<String>();
        for (var claim : sources) {
            var source = facts.apply(claim.sourceEventId());
            inputs.add(claim.sourceEventId() + ":" + claim.kind() + ":" + claim.linkFingerprint() + ":"
                    + source.map(value -> value.fingerprint().value()).orElse("missing"));
            if (searchSelected.contains(claim.sourceEventId())) {
                combined.put(claim.sourceEventId(), claim);
                continue;
            }
            var reason =
                    source.isEmpty() ? "CLAIM_SOURCE_FACTS_MISSING" : rejection(source.orElseThrow(), target, ranking);
            if (reason == null && !claim.implied() && explicitCount >= limit) reason = "CLAIM_LIMIT";
            if (reason == null && claim.implied() && impliedCount >= impliedLimit) reason = "IMPLIED_CLAIM_LIMIT";
            if (reason != null) {
                ineligible.merge(reason, 1L, Long::sum);
                continue;
            }
            if (claim.implied()) impliedCount++;
            else explicitCount++;
            claimOnly.add(new Pair(
                    source.orElseThrow(), claim, signals(source.orElseThrow(), target, ranking, claim.implied())));
        }
        return new Selection(Map.copyOf(combined), List.copyOf(claimOnly), Map.copyOf(ineligible), fingerprint(inputs));
    }

    /**
     * Identity of the claim input: changes whenever a link appears, changes or disappears, and when
     * the facts of a claimed source arrive or change, since they decide its admission.
     */
    private static Optional<Fingerprint> fingerprint(List<String> inputs) {
        if (inputs.isEmpty()) return Optional.empty();
        return Optional.of(Fingerprint.sha256(
                "article-claims-v1|" + inputs.stream().sorted().collect(Collectors.joining(","))));
    }

    private static String rejection(
            CandidateEventFacts source, CandidateEventFacts target, CandidateRankingPolicy ranking) {
        if (source.eventId().equals(target.eventId())) return "CLAIM_SELF_PAIR";
        if (source.consistencyStatus() != CandidateEventFacts.ConsistencyStatus.CONSISTENT
                || target.consistencyStatus() != CandidateEventFacts.ConsistencyStatus.CONSISTENT) {
            return "CLAIM_INCONSISTENT_EVENT";
        }
        if (source.lifecycleStatus() == CandidateEventFacts.LifecycleStatus.UNKNOWN
                || target.lifecycleStatus() == CandidateEventFacts.LifecycleStatus.UNKNOWN) {
            return "CLAIM_UNKNOWN_LIFECYCLE";
        }
        if (ranking.probableDuplicate(source, target)) return "CLAIM_PROBABLE_DUPLICATE";
        return null;
    }

    static CandidateSignals signals(
            CandidateEventFacts source, CandidateEventFacts target, CandidateRankingPolicy ranking, boolean implied) {
        var codes = new ArrayList<String>();
        codes.add(REASON);
        if (implied) codes.add(IMPLIED_CLAIM);
        if (source.identityStatus() != CandidateEventFacts.IdentityStatus.CONFIRMED
                || target.identityStatus() != CandidateEventFacts.IdentityStatus.CONFIRMED) {
            codes.add(PROVISIONAL_IDENTITY);
        }
        var evaluation = ranking.evaluate(source, target);
        if (evaluation.eligible()) {
            var search = evaluation.signals();
            codes.addAll(search.reasonCodes());
            return new CandidateSignals(
                    search.temporalProximityScore(),
                    search.entityOverlapScore(),
                    search.typeCompatibilityScore(),
                    search.sharedEntityCount(),
                    search.timeDistanceSeconds(),
                    search.score(),
                    codes);
        }
        codes.add(evaluation.reason());
        var distance = source.timeStart() == null || target.timeStart() == null
                ? 0L
                : Duration.between(source.timeStart(), target.timeStart()).abs().toSeconds();
        return new CandidateSignals(0.0, 0.0, 0.0, 0, distance, 0.0, codes);
    }

    static Fingerprint evaluation(Fingerprint search, String origin, ClaimSource claim) {
        return Fingerprint.sha256(search.value() + "|" + origin + "|" + claim.linkFingerprint());
    }

    record Pair(CandidateEventFacts source, ClaimSource claim, CandidateSignals signals) {}

    /**
     * {@code combined}: claim sources already selected by search; {@code claimOnly}: sources selected
     * only because of the claim, at most the limit; {@code ineligible}: counts by CLAIM_* reason.
     */
    record Selection(
            Map<UUID, ClaimSource> combined,
            List<Pair> claimOnly,
            Map<String, Long> ineligible,
            Optional<Fingerprint> fingerprint) {}
}
