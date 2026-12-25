package dev.vlfors.chainnews.candidates.internal.application.generation;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateClaimLinkStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateEventFactsStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePendingPropositionStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePoolReader;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePropositionLinkStore;
import dev.vlfors.chainnews.candidates.internal.application.port.ImpactSignatureStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateGenerationStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSearchSettings;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSearchTelemetry;
import dev.vlfors.chainnews.candidates.internal.application.ranking.BoundedCandidatePool;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateRankingPolicy;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateSignals;
import dev.vlfors.chainnews.candidates.internal.domain.Fingerprint;
import dev.vlfors.chainnews.candidates.internal.domain.DiscoveryChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/** Application use case; caller supplies the transaction boundary. */
public final class GenerateCandidateTarget {
    private static final Logger log = LoggerFactory.getLogger(GenerateCandidateTarget.class);

    private final CandidateEventFactsStore factsStore;
    private final CandidateGenerationStore generationStore;
    private final BoundedCandidatePool pool;
    private final CandidateRankingPolicy ranking;
    private final CandidateSearchSettings config;
    private final CandidateSearchTelemetry telemetry;
    private final CandidateClaimLinkStore claimLinks;
    private final CandidatePropositionLinkStore propositionLinks;
    private final CandidatePoolReader poolReader;
    private final ImpactSignatureStore impactSignatures;
    private final CandidatePendingPropositionStore pendingPropositions;

    public GenerateCandidateTarget(
            CandidateEventFactsStore factsStore,
            CandidateGenerationStore generationStore,
            BoundedCandidatePool pool,
            CandidateRankingPolicy ranking,
            CandidateSearchSettings config,
            CandidateSearchTelemetry telemetry,
            CandidateClaimLinkStore claimLinks) {
        this(factsStore, generationStore, pool, ranking, config, telemetry, claimLinks, null, null);
    }

    public GenerateCandidateTarget(
            CandidateEventFactsStore factsStore,
            CandidateGenerationStore generationStore,
            BoundedCandidatePool pool,
            CandidateRankingPolicy ranking,
            CandidateSearchSettings config,
            CandidateSearchTelemetry telemetry,
            CandidateClaimLinkStore claimLinks,
            CandidatePropositionLinkStore propositionLinks,
            CandidatePoolReader poolReader) {
        this(
                factsStore,
                generationStore,
                pool,
                ranking,
                config,
                telemetry,
                claimLinks,
                propositionLinks,
                poolReader,
                null);
    }

    public GenerateCandidateTarget(
            CandidateEventFactsStore factsStore,
            CandidateGenerationStore generationStore,
            BoundedCandidatePool pool,
            CandidateRankingPolicy ranking,
            CandidateSearchSettings config,
            CandidateSearchTelemetry telemetry,
            CandidateClaimLinkStore claimLinks,
            CandidatePropositionLinkStore propositionLinks,
            CandidatePoolReader poolReader,
            ImpactSignatureStore impactSignatures) {
        this(
                factsStore,
                generationStore,
                pool,
                ranking,
                config,
                telemetry,
                claimLinks,
                propositionLinks,
                poolReader,
                impactSignatures,
                null);
    }

    public GenerateCandidateTarget(
            CandidateEventFactsStore factsStore,
            CandidateGenerationStore generationStore,
            BoundedCandidatePool pool,
            CandidateRankingPolicy ranking,
            CandidateSearchSettings config,
            CandidateSearchTelemetry telemetry,
            CandidateClaimLinkStore claimLinks,
            CandidatePropositionLinkStore propositionLinks,
            CandidatePoolReader poolReader,
            ImpactSignatureStore impactSignatures,
            CandidatePendingPropositionStore pendingPropositions) {
        this.factsStore = factsStore;
        this.generationStore = generationStore;
        this.pool = pool;
        this.ranking = ranking;
        this.config = config;
        this.telemetry = telemetry;
        this.claimLinks = claimLinks;
        this.propositionLinks = propositionLinks;
        this.poolReader = poolReader;
        this.impactSignatures = impactSignatures;
        this.pendingPropositions = pendingPropositions;
    }

    public Outcome execute(UUID targetEventId, long capturedRevision) {
        generationStore.lockConfiguration(config.configGeneration(), config.configFingerprint());
        var currentRevision = generationStore.lockTarget(targetEventId);
        if (currentRevision < capturedRevision)
            throw new IllegalStateException("captured dirty revision is in the future");
        var target = factsStore
                .find(targetEventId)
                .orElseThrow(() -> new IllegalStateException("target facts missing: " + targetEventId));
        var bounded = pool.build(target);
        var ranked = ranking.rank(target, bounded.sources(), bounded.hubs());
        // The open endpoint lifecycle owns these pairs, including after both endpoints bind to Events.
        var openOwnedSources = config.propositionV2Enabled() && pendingPropositions != null
                ? Set.copyOf(pendingPropositions.openOwnedCausesOf(targetEventId))
                : Set.<UUID>of();
        var legacyRanked = ranked.stream()
                .filter(item -> !openOwnedSources.contains(item.sourceEventId()))
                .toList();
        var rankedSelection = selectSearch(legacyRanked);
        var rankedSelected = rankedSelection.selected();
        var rankedRetained = rankedSelection.retained();
        var searchSelected = rankedSelected.size();
        var searchSelectedIds = new LinkedHashSet<UUID>();
        rankedSelected.forEach(item -> searchSelectedIds.add(item.sourceEventId()));
        var claims = ArticleClaimSources.select(
                target,
                config.propositionV2Enabled()
                        ? List.of()
                        : claimLinks.claimCauses(targetEventId, config.impliedClaimsEnabled()),
                searchSelectedIds,
                config.maxClaimSourcesPerTarget(),
                config.maxImpliedClaimSourcesPerTarget(),
                factsStore::find,
                ranking);
        var propositions = config.propositionV2Enabled() && propositionLinks != null
                ? PropositionSources.select(
                        target,
                        propositionLinks.positiveCauses(targetEventId).stream()
                                .filter(source -> !openOwnedSources.contains(source.sourceEventId()))
                                .toList(),
                        searchSelectedIds,
                        config.propositionSourceQuota(),
                        factsStore::find,
                        ranking)
                : new PropositionSources.Selection(List.of(), List.of(), Map.of(), Optional.empty());
        var occupiedSourceIds = new LinkedHashSet<>(searchSelectedIds);
        occupiedSourceIds.addAll(openOwnedSources);
        var unknown = unknownTime(target, occupiedSourceIds);
        var impact = impact(target, occupiedSourceIds);
        // A channel-local quota reserves fair capacity; it is not a global rejection. When the anchor channel
        // leaves capacity unused, let proposition and impact channels consume that capacity round-robin. This
        // removes arrival-order dependence without comparing their uncalibrated raw scores.
        var unusedAnchorCapacity = Math.max(0, config.topK() - searchSelected);
        var exhaustedChannels = (propositions.quotaRejected().isEmpty() ? 0 : 1)
                + (impact.quotaRejected().isEmpty() ? 0 : 1);
        var spilloverCapacity = Math.min(unusedAnchorCapacity, exhaustedChannels);
        var spillover = spillover(propositions, impact, spilloverCapacity);
        propositions = spillover.propositions();
        impact = spillover.impact();
        // Without extra sources the pool fingerprint is the search one, so search-only targets keep their runs.
        var poolFingerprint = bounded.fingerprint();
        if (claims.fingerprint().isPresent()) {
            poolFingerprint = Fingerprint.sha256(poolFingerprint.value() + "|"
                    + claims.fingerprint().orElseThrow().value());
        }
        if (propositions.fingerprint().isPresent()) {
            poolFingerprint = Fingerprint.sha256(poolFingerprint.value() + "|"
                    + propositions.fingerprint().orElseThrow().value());
        }
        if (!unknown.isEmpty()) {
            poolFingerprint = Fingerprint.sha256(poolFingerprint.value() + "|unknown-time|"
                    + unknown.stream()
                            .map(source -> source.eventId().toString())
                            .sorted()
                            .collect(Collectors.joining(",")));
        }
        if (impact.fingerprint().isPresent()) {
            poolFingerprint = Fingerprint.sha256(poolFingerprint.value() + "|"
                    + impact.fingerprint().orElseThrow().value());
        }
        if (!openOwnedSources.isEmpty()) {
            poolFingerprint = Fingerprint.sha256(poolFingerprint.value() + "|open-owned|"
                    + openOwnedSources.stream().map(UUID::toString).sorted().collect(Collectors.joining(",")));
        }
        var active = generationStore.active(targetEventId);
        recordEvaluation(
                bounded,
                ranked,
                rankedSelected,
                claims,
                propositions,
                unknown.size(),
                impact.only().size());
        var funnel = bounded.funnel()
                .with("selected.search", searchSelected)
                .with("selected.claim", claims.claimOnly().size())
                .with("selected.proposition", propositions.only().size())
                .with("selected.unknownTime", unknown.size())
                .with("selected.impact", impact.only().size())
                // Retain this field in persisted funnel snapshots.
                .with("selected.pendingProposition", 0)
                .with("excluded.openEndpointOwned", openOwnedSources.size());
        if (active.isPresent()
                && active.orElseThrow().targetFactsFingerprint().equals(target.fingerprint())
                && active.orElseThrow().configFingerprint().equals(config.configFingerprint())
                && active.orElseThrow().poolFingerprint().equals(poolFingerprint)) {
            if (!generationStore.refreshNeedsManifest(targetEventId)) {
                telemetry.searchRun(Outcome.NO_CHANGE.name());
                log.info(
                        "candidate run outcome=NO_CHANGE targetId={} revision={} poolBefore={} poolAfter={} truncated={} poolFingerprint={}",
                        targetEventId,
                        capturedRevision,
                        bounded.sizeBefore(),
                        bounded.sizeAfter(),
                        bounded.truncated(),
                        poolFingerprint);
                return Outcome.NO_CHANGE;
            }
            telemetry.targetRefresh("manifest_published");
        }
        var selected = new ArrayList<CandidateGenerationStore.SelectedPair>();
        for (var item : rankedSelected) {
            var source = bounded.sources().stream()
                    .filter(it -> it.eventId().equals(item.sourceEventId()))
                    .findFirst()
                    .orElseThrow();
            var claim = claims.combined().get(source.eventId());
            if (claim == null) {
                selected.add(new CandidateGenerationStore.SelectedPair(
                        source, item.signals(), selected.size() + 1, evaluation(source, target)));
            } else {
                var origin = CandidateGenerationStore.SelectedPair.SEARCH_AND_ARTICLE_CLAIM;
                selected.add(new CandidateGenerationStore.SelectedPair(
                        source,
                        item.signals(),
                        selected.size() + 1,
                        ArticleClaimSources.evaluation(evaluation(source, target), origin, claim),
                        origin));
            }
        }
        var claimOnlyIds = new LinkedHashSet<UUID>();
        for (var pair : claims.claimOnly()) {
            claimOnlyIds.add(pair.source().eventId());
            var origin = CandidateGenerationStore.SelectedPair.ARTICLE_CLAIM;
            selected.add(new CandidateGenerationStore.SelectedPair(
                    pair.source(),
                    pair.signals(),
                    selected.size() + 1,
                    ArticleClaimSources.evaluation(evaluation(pair.source(), target), origin, pair.claim()),
                    origin));
        }
        for (var pair : propositions.only()) {
            claimOnlyIds.add(pair.source().eventId());
            var origin = CandidateGenerationStore.SelectedPair.PROPOSITION;
            selected.add(new CandidateGenerationStore.SelectedPair(
                    pair.source(),
                    pair.signals(),
                    selected.size() + 1,
                    Fingerprint.sha256(evaluation(pair.source(), target).value() + "|" + origin + "|"
                            + pair.proposition().linkFingerprint()),
                    origin));
        }
        for (var source : unknown) {
            claimOnlyIds.add(source.eventId());
            var codes = new ArrayList<String>();
            codes.add(UnknownTimeSources.REASON);
            selected.add(new CandidateGenerationStore.SelectedPair(
                    source,
                    new CandidateSignals(0.0, 0.0, 0.0, 0, 0L, 0.0, codes),
                    selected.size() + 1,
                    evaluation(source, target),
                    CandidateGenerationStore.SelectedPair.UNKNOWN_TIME));
        }
        for (var pair : impact.only()) {
            claimOnlyIds.add(pair.source().eventId());
            selected.add(new CandidateGenerationStore.SelectedPair(
                    pair.source(),
                    pair.signals(),
                    selected.size() + 1,
                    Fingerprint.sha256(evaluation(pair.source(), target).value() + "|IMPACT_EXPOSURE|"
                            + pair.impact().fingerprint().value()),
                    CandidateGenerationStore.SelectedPair.IMPACT_EXPOSURE));
        }
        for (var index = 0; index < selected.size(); index++) {
            var pair = selected.get(index);
            if (!impact.alsoOnSelected().contains(pair.source().eventId())) continue;
            selected.set(
                    index,
                    new CandidateGenerationStore.SelectedPair(
                            pair.source(),
                            pair.signals(),
                            pair.rank(),
                            pair.evaluationFingerprint(),
                            pair.origin() + "+IMPACT_EXPOSURE"));
        }
        var selectedIds = new LinkedHashSet<UUID>();
        selected.forEach(pair -> selectedIds.add(pair.source().eventId()));
        for (var item : rankedRetained) {
            if (claimOnlyIds.contains(item.sourceEventId())) continue;
            var source = bounded.sources().stream()
                    .filter(it -> it.eventId().equals(item.sourceEventId()))
                    .findFirst()
                    .orElseThrow();
            var fingerprint = evaluation(source, target);
            var signals = item.signals();
            selected.add(new CandidateGenerationStore.SelectedPair(
                    source,
                    signals,
                    selected.size() + 1,
                    fingerprint,
                    CandidateGenerationStore.SelectedPair.SEARCH,
                    List.of(DiscoveryChannel.legacy(
                            CandidateGenerationStore.SelectedPair.SEARCH,
                            selected.size() + 1,
                            signals,
                            fingerprint,
                            false))));
        }
        var outsidePool = claims.claimOnly().size()
                + propositions.only().size()
                + unknown.size()
                + impact.only().size();
        var channelCount = searchSelected + outsidePool;
        var channelContributions =
                new ArrayList<CandidateGenerationStore.SelectedPair>(selected.subList(0, channelCount));
        propositions.quotaRejected().forEach(pair -> channelContributions.add(retainedProposition(pair, target)));
        impact.quotaRejected().forEach(pair -> channelContributions.add(retainedImpact(pair, target)));
        channelContributions.stream()
                .collect(Collectors.groupingBy(CandidateGenerationStore.SelectedPair::origin, Collectors.counting()))
                .forEach(telemetry::selected);
        var mergedChannels = SelectedSourceMerger.merge(channelContributions);
        var chosen = mergedChannels.stream()
                .filter(pair -> pair.channels().stream()
                        .anyMatch(channel -> DiscoveryChannel.SELECTED.equals(channel.quotaDecision())))
                .toList();
        var auditOnly = mergedChannels.stream()
                .filter(pair -> pair.channels().stream()
                        .noneMatch(channel -> DiscoveryChannel.SELECTED.equals(channel.quotaDecision())))
                .toList();
        mergedChannels.stream()
                .flatMap(pair -> pair.channels().stream())
                .collect(Collectors.groupingBy(
                        channel -> channel.channel() + "\0" + channel.channelVersion(), Collectors.counting()))
                .forEach((key, count) -> {
                    var separator = key.indexOf('\0');
                    telemetry.selectedChannel(key.substring(0, separator), key.substring(separator + 1), count);
                });
        var chosenIds = new LinkedHashSet<UUID>();
        chosen.forEach(pair -> chosenIds.add(pair.source().eventId()));
        var retainedPairs = new ArrayList<CandidateGenerationStore.SelectedPair>();
        retainedPairs.addAll(auditOnly);
        var retainedIds = auditOnly.stream()
                .map(pair -> pair.source().eventId())
                .collect(Collectors.toCollection(LinkedHashSet::new));
        for (var pair : selected.subList(channelCount, selected.size())) {
            if (chosenIds.contains(pair.source().eventId())
                    || retainedIds.contains(pair.source().eventId())) continue;
            retainedPairs.add(pair);
            retainedIds.add(pair.source().eventId());
        }
        selected = new ArrayList<>(chosen);
        var nextRank = selected.size() + 1;
        for (var pair : retainedPairs) {
            selected.add(new CandidateGenerationStore.SelectedPair(
                    pair.source(),
                    pair.signals(),
                    nextRank++,
                    pair.evaluationFingerprint(),
                    pair.origin(),
                    pair.channels()));
        }
        var uniqueSelected = chosen.size();
        var claimAudit =
                Math.min(claims.claimOnly().size() + propositions.only().size(), uniqueSelected);
        var supplementalAudit =
                Math.min(unknown.size() + impact.only().size(), Math.max(0, uniqueSelected - claimAudit));
        var ineligible = new TreeMap<>(bounded.ineligibleCounts());
        claims.ineligible().forEach((reason, count) -> ineligible.merge(reason, count, Long::sum));
        propositions.ineligible().forEach((reason, count) -> ineligible.merge(reason, count, Long::sum));
        impact.ineligible().forEach((reason, count) -> ineligible.merge(reason, count, Long::sum));
        if (!openOwnedSources.isEmpty())
            ineligible.merge("OPEN_ENDPOINT_OWNED", (long) openOwnedSources.size(), Long::sum);
        var correlationId = UUID.randomUUID();
        var causationId = UUID.randomUUID();
        generationStore.replace(new CandidateGenerationStore.Replacement(
                UUID.randomUUID(),
                targetEventId,
                capturedRevision,
                target,
                config.configGeneration(),
                config.searchVersion(),
                config.configFingerprint(),
                poolFingerprint,
                config.auditSnapshot(),
                bounded.sizeBefore(),
                bounded.sizeAfter(),
                bounded.truncated(),
                config.topK(),
                config.auditTopM(),
                selected,
                ineligible,
                removalReasons(active, target, ranked, selectedIds),
                correlationId,
                causationId,
                uniqueSelected,
                claimAudit,
                supplementalAudit,
                funnel.asMap()));
        telemetry.searchRun(Outcome.REPLACED.name());
        log.info(
                "candidate run outcome=REPLACED targetId={} revision={} poolBefore={} poolAfter={} truncated={} claimSources={} poolFingerprint={} correlationId={} funnel={}",
                targetEventId,
                capturedRevision,
                bounded.sizeBefore(),
                bounded.sizeAfter(),
                bounded.truncated(),
                claims.claimOnly().size(),
                poolFingerprint,
                correlationId,
                funnel.asMap());
        return Outcome.REPLACED;
    }

    private Fingerprint evaluation(CandidateEventFacts source, CandidateEventFacts target) {
        return Fingerprint.sha256(source.fingerprint() + "|" + target.fingerprint() + "|" + config.configFingerprint());
    }

    private CandidateGenerationStore.SelectedPair retainedProposition(
            PropositionSources.Pair pair, CandidateEventFacts target) {
        var fingerprint = Fingerprint.sha256(evaluation(pair.source(), target).value() + "|PROPOSITION|"
                + pair.proposition().linkFingerprint());
        return new CandidateGenerationStore.SelectedPair(
                pair.source(),
                pair.signals(),
                1,
                fingerprint,
                CandidateGenerationStore.SelectedPair.PROPOSITION,
                List.of(DiscoveryChannel.legacy(
                        CandidateGenerationStore.SelectedPair.PROPOSITION, 1, pair.signals(), fingerprint, false)));
    }

    private CandidateGenerationStore.SelectedPair retainedImpact(
            ImpactExposureSources.Pair pair, CandidateEventFacts target) {
        var fingerprint = Fingerprint.sha256(evaluation(pair.source(), target).value() + "|IMPACT_EXPOSURE|"
                + pair.impact().fingerprint().value());
        return new CandidateGenerationStore.SelectedPair(
                pair.source(),
                pair.signals(),
                1,
                fingerprint,
                CandidateGenerationStore.SelectedPair.IMPACT_EXPOSURE,
                List.of(DiscoveryChannel.legacy(
                        CandidateGenerationStore.SelectedPair.IMPACT_EXPOSURE, 1, pair.signals(), fingerprint, false)));
    }

    private static Spillover spillover(
            PropositionSources.Selection propositions, ImpactExposureSources.Selection impact, int capacity) {
        if (capacity == 0
                || propositions.quotaRejected().isEmpty()
                        && impact.quotaRejected().isEmpty()) {
            return new Spillover(propositions, impact);
        }
        var propositionSelected = new ArrayList<>(propositions.only());
        var impactSelected = new ArrayList<>(impact.only());
        var propositionIndex = 0;
        var impactIndex = 0;
        var propositionPromoted = 0;
        var impactPromoted = 0;
        while (capacity > 0
                && (propositionIndex < propositions.quotaRejected().size()
                        || impactIndex < impact.quotaRejected().size())) {
            if (propositionIndex < propositions.quotaRejected().size() && capacity > 0) {
                propositionSelected.add(propositions.quotaRejected().get(propositionIndex++));
                propositionPromoted++;
                capacity--;
            }
            if (impactIndex < impact.quotaRejected().size() && capacity > 0) {
                impactSelected.add(impact.quotaRejected().get(impactIndex++));
                impactPromoted++;
                capacity--;
            }
        }
        var promotedPropositions = new PropositionSources.Selection(
                List.copyOf(propositionSelected),
                List.copyOf(propositions
                        .quotaRejected()
                        .subList(propositionIndex, propositions.quotaRejected().size())),
                decrement(propositions.ineligible(), "PROPOSITION_LIMIT", propositionPromoted),
                propositions.fingerprint());
        var promotedImpact = new ImpactExposureSources.Selection(
                List.copyOf(impactSelected),
                List.copyOf(impact.quotaRejected()
                        .subList(impactIndex, impact.quotaRejected().size())),
                impact.alsoOnSelected(),
                decrement(impact.ineligible(), "IMPACT_EXPOSURE_LIMIT", impactPromoted),
                impact.fingerprint());
        return new Spillover(promotedPropositions, promotedImpact);
    }

    private static Map<String, Long> decrement(Map<String, Long> counts, String key, int amount) {
        if (amount == 0) return counts;
        var adjusted = new TreeMap<>(counts);
        var remaining = adjusted.getOrDefault(key, 0L) - amount;
        if (remaining <= 0) adjusted.remove(key);
        else adjusted.put(key, remaining);
        return Map.copyOf(adjusted);
    }

    private record Spillover(PropositionSources.Selection propositions, ImpactExposureSources.Selection impact) {}

    private List<CandidateEventFacts> unknownTime(CandidateEventFacts target, Set<UUID> alreadySelected) {
        if (config.unknownTimeSourceQuota() <= 0 || poolReader == null) return List.of();
        var found = new LinkedHashMap<UUID, CandidateEventFacts>();
        for (var anchor : target.entities()) {
            if (anchor.provisional() || !anchor.recognized()) continue;
            for (var source : poolReader.findUnknownTimeSources(
                    target, anchor.entityId(), anchor.anchorGroupKey(), config.unknownTimeSourceQuota())) {
                found.putIfAbsent(source.eventId(), source);
            }
        }
        return UnknownTimeSources.select(List.copyOf(found.values()), alreadySelected, config.unknownTimeSourceQuota());
    }

    private ImpactExposureSources.Selection impact(CandidateEventFacts target, Set<UUID> alreadySelected) {
        if (!config.impactExposureEnabled() || config.impactExposureQuota() <= 0 || impactSignatures == null) {
            return new ImpactExposureSources.Selection(List.of(), List.of(), Set.of(), Map.of(), Optional.empty());
        }
        var exposure = impactSignatures.exposure(target.eventId());
        if (exposure.isEmpty()) {
            return new ImpactExposureSources.Selection(List.of(), List.of(), Set.of(), Map.of(), Optional.empty());
        }
        var found = impactSignatures.overlapping(exposure.orElseThrow(), config.impactExposureTopN()).stream()
                .map(signature -> new ImpactExposureSources.Candidate(
                        factsStore.find(signature.eventId()).orElse(null), signature))
                .toList();
        return ImpactExposureSources.select(
                target, exposure.orElseThrow(), found, alreadySelected, config.impactExposureQuota());
    }

    private SearchSelection selectSearch(List<CandidateRankingPolicy.RankedCandidate> ranked) {
        var selected = new ArrayList<CandidateRankingPolicy.RankedCandidate>();
        var retained = new ArrayList<CandidateRankingPolicy.RankedCandidate>();
        for (var item : ranked) {
            if (selected.size() >= config.topK()) {
                retained.add(item);
                continue;
            }
            selected.add(item);
        }
        return new SearchSelection(List.copyOf(selected), List.copyOf(retained));
    }

    private record SearchSelection(
            List<CandidateRankingPolicy.RankedCandidate> selected,
            List<CandidateRankingPolicy.RankedCandidate> retained) {}

    private void recordEvaluation(
            BoundedCandidatePool.Result bounded,
            List<CandidateRankingPolicy.RankedCandidate> ranked,
            List<CandidateRankingPolicy.RankedCandidate> rankedSelected,
            ArticleClaimSources.Selection claims,
            PropositionSources.Selection propositions,
            int unknownSelected,
            int impactSelected) {
        var searchSelected = rankedSelected.size();
        if (bounded.funnel().emptiedAt() != null)
            telemetry.emptyPool(bounded.funnel().emptiedAt());
        telemetry.poolSize("before", bounded.sizeBefore());
        telemetry.poolSize("after", bounded.sizeAfter());
        if (bounded.truncated()) telemetry.poolTruncated();
        telemetry.selectedSize(searchSelected
                + claims.claimOnly().size()
                + propositions.only().size()
                + unknownSelected
                + impactSelected);
        bounded.ineligibleCounts().forEach((reason, count) -> telemetry.pairsEvaluated("INELIGIBLE", reason, count));
        claims.ineligible().forEach((reason, count) -> telemetry.pairsEvaluated("INELIGIBLE", reason, count));
        if (searchSelected > 0) telemetry.pairsEvaluated("SELECTED", "ELIGIBLE", searchSelected);
        var anchorGroupSelected = rankedSelected.stream()
                .filter(item -> item.signals().reasonCodes().contains(CandidateRankingPolicy.ANCHOR_GROUP))
                .count();
        if (anchorGroupSelected > 0) {
            telemetry.pairsEvaluated("SELECTED", CandidateRankingPolicy.ANCHOR_GROUP, anchorGroupSelected);
        }
        // REL-43: pairs found only through a provisional (unconfirmed) entity — the cost of the REL-41 flag.
        var provisionalSelected = rankedSelected.stream()
                .filter(item -> item.signals().reasonCodes().contains(CandidateRankingPolicy.PROVISIONAL_ANCHOR))
                .count();
        if (provisionalSelected > 0) {
            telemetry.pairsEvaluated("SELECTED", CandidateRankingPolicy.PROVISIONAL_ANCHOR, provisionalSelected);
        }
        var impliedSelected = claims.claimOnly().stream()
                .filter(pair -> pair.claim().implied())
                .count();
        var explicitSelected = claims.claimOnly().size() - impliedSelected;
        if (explicitSelected > 0) telemetry.pairsEvaluated("SELECTED", ArticleClaimSources.REASON, explicitSelected);
        if (impliedSelected > 0) {
            telemetry.pairsEvaluated("SELECTED", ArticleClaimSources.IMPLIED_CLAIM, impliedSelected);
        }
        if (!propositions.only().isEmpty()) {
            telemetry.pairsEvaluated(
                    "SELECTED", PropositionSources.REASON, propositions.only().size());
        }
        if (unknownSelected > 0) telemetry.pairsEvaluated("SELECTED", UnknownTimeSources.REASON, unknownSelected);
        if (impactSelected > 0) telemetry.pairsEvaluated("SELECTED", ImpactExposureSources.REASON, impactSelected);
        var retained = Math.max(0, ranked.size() - searchSelected);
        if (retained > 0) telemetry.pairsEvaluated("NOT_SELECTED", "ELIGIBLE", retained);
    }

    /**
     * A pair that left the active set is {@code RANK_DISPLACED} while it is still eligible,
     * including when the bounded pool truncated it, and {@code NO_LONGER_ELIGIBLE} otherwise.
     */
    private Map<UUID, String> removalReasons(
            Optional<CandidateGenerationStore.ActiveGeneration> active,
            CandidateEventFacts target,
            List<CandidateRankingPolicy.RankedCandidate> ranked,
            Set<UUID> selected) {
        if (active.isEmpty()) return Map.of();
        var previous = active.orElseThrow();
        var rankedIds = new LinkedHashSet<UUID>();
        ranked.forEach(item -> rankedIds.add(item.sourceEventId()));
        var reasons = new LinkedHashMap<UUID, String>();
        var searchChanged = !previous.searchVersion().equals(config.searchVersion());
        var configChanged = !previous.configFingerprint().equals(config.configFingerprint());
        for (var sourceId : previous.selectedEvaluations().keySet()) {
            if (selected.contains(sourceId)) continue;
            var stillEligible = rankedIds.contains(sourceId)
                    || factsStore
                            .find(sourceId)
                            .map(source -> ranking.evaluate(source, target).eligible())
                            .orElse(false);
            reasons.put(sourceId, CandidateRemovalReason.of(searchChanged, configChanged, stillEligible));
        }
        return Map.copyOf(reasons);
    }

    public enum Outcome {
        REPLACED,
        NO_CHANGE
    }
}
