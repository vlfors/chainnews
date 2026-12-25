package dev.vlfors.chainnews;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Benchmark-only gate in front of a paid provider call. Normal operation keeps no benchmark history.
 * The live runner pauses analysis until candidate discovery is frozen and closes the
 * whole fence at the work deadline.
 */
public final class BenchmarkDispatchFence {
    private static volatile boolean closed;
    private static volatile boolean paidAnalysisOpen = true;
    private static volatile boolean paidReviewOpen = true;
    private static Limits limits = Limits.unlimited();
    private static long calls;
    private static long pairAttempts;
    private static long inputTokens;
    private static long outputTokens;
    private static boolean usageAccountingComplete = true;
    private static String stopReason;
    private static Set<String> frozenPairKeys;
    private static Map<String, PairChannel> frozenPairChannels;
    private static long effectiveMaxSearchUniquePairs = Long.MAX_VALUE;
    private static long effectiveReservedPropositionUniquePairs;
    private static long effectiveReservedOpenEndpointUniquePairs;
    private static long releasedPropositionUniquePairs;
    private static long releasedOpenEndpointUniquePairs;
    private static RunHistory history;
    private static final Set<AnalysisLimit> exhaustedAnalysisLimits = EnumSet.noneOf(AnalysisLimit.class);
    private static String finalReviewReservationKey;
    private static long finalReviewReservedCalls;

    private BenchmarkDispatchFence() {}

    private static final class RunHistory {
        private final Map<String, PairChannel> uniquePairs = new HashMap<>();
        private final Map<PairChannel, Long> uniqueByChannel = new EnumMap<>(PairChannel.class);
        private final Map<String, Integer> reviewReservations = new HashMap<>();
        private final Set<String> dispatchedReviewTiers = new LinkedHashSet<>();
    }

    public static synchronized void open() {
        closed = false;
    }

    public static synchronized void close() {
        closed = true;
        paidAnalysisOpen = false;
        paidReviewOpen = false;
    }

    public static synchronized void stop(String reason) {
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("stop reason is required");
        closeFor(reason);
    }

    /** Configures and starts tracking one live run. */
    public static synchronized void configure(Limits configured) {
        clearState(Objects.requireNonNull(configured));
        history = new RunHistory();
    }

    public static synchronized void reset() {
        clearState(Limits.unlimited());
        history = null;
    }

    private static void clearState(Limits configured) {
        limits = configured;
        calls = 0;
        pairAttempts = 0;
        inputTokens = 0;
        outputTokens = 0;
        usageAccountingComplete = true;
        stopReason = null;
        frozenPairKeys = null;
        frozenPairChannels = null;
        effectiveMaxSearchUniquePairs = configured.maxSearchUniquePairs();
        effectiveReservedPropositionUniquePairs = configured.reservedPropositionUniquePairs();
        effectiveReservedOpenEndpointUniquePairs = configured.reservedOpenEndpointUniquePairs();
        releasedPropositionUniquePairs = 0;
        releasedOpenEndpointUniquePairs = 0;
        exhaustedAnalysisLimits.clear();
        finalReviewReservationKey = null;
        finalReviewReservedCalls = 0;
        paidAnalysisOpen = true;
        paidReviewOpen = true;
        closed = false;
    }

    /** Holds analysis and review workers while extraction, embedding and hydration settle. */
    public static synchronized void pausePaidAnalysis() {
        paidAnalysisOpen = false;
        paidReviewOpen = false;
    }

    /** Opens the frozen candidate set for paid analysis and review. */
    public static synchronized void openPaidAnalysis() {
        requireFrozenManifestAndReleasedFinalReview();
        paidAnalysisOpen = true;
        paidReviewOpen = true;
    }

    /** Opens Luna analysis while Terra/Sol remain fenced for an admission preflight. */
    public static synchronized void openPaidAnalysisOnly() {
        requireFrozenManifestAndReleasedFinalReview();
        paidAnalysisOpen = true;
        paidReviewOpen = false;
    }

    /** Opens Terra/Sol only after the persisted admission preview has passed. */
    public static synchronized void openPaidReview() {
        if (closed) throw new BenchmarkDispatchClosedException(stopReason);
        if (!paidAnalysisOpen) throw new IllegalStateException("paid analysis must open before paid review");
        if (frozenPairKeys == null) {
            throw new IllegalStateException("analysis candidate manifest must be frozen before paid analysis opens");
        }
        paidReviewOpen = true;
    }

    private static void requireFrozenManifestAndReleasedFinalReview() {
        if (closed) throw new BenchmarkDispatchClosedException(stopReason);
        if (frozenPairKeys == null) {
            throw new IllegalStateException("analysis candidate manifest must be frozen before paid analysis opens");
        }
        if (finalReviewReservationKey != null && finalReviewReservedCalls > 0) {
            throw new IllegalStateException(
                    "priority final-path review capacity must be consumed or released before paid analysis opens");
        }
    }

    /**
     * Protects a complete run-final review cycle before the lower-priority paid queue is opened. The
     * reservation is dynamic and belongs to one immutable path-plan fingerprint. Calls are consumed from the
     * reservation by {@link Stage#FINAL_REVIEW}; analysis admission treats the unconsumed part as unavailable.
     * The reservation is scheduling priority, not a second call ceiling: newly discovered alternative paths may
     * continue against the run-wide call limit after the initial estimate is consumed.
     */
    public static synchronized FinalReviewReservation reserveFinalReviewCapacity(String planKey, long maximumCalls) {
        if (planKey == null || planKey.isBlank()) {
            throw new IllegalArgumentException("final review plan key is required");
        }
        if (maximumCalls < 0) throw new IllegalArgumentException("final review call reserve must not be negative");
        if (closed) throw new BenchmarkDispatchClosedException(stopReason);
        if (paidAnalysisOpen) {
            throw new IllegalStateException("paid analysis must be paused while final review capacity is reserved");
        }
        if (finalReviewReservationKey != null && !finalReviewReservationKey.equals(planKey)) {
            throw new IllegalStateException("another final review plan already owns the reservation");
        }
        if (finalReviewReservationKey != null && finalReviewReservedCalls != maximumCalls) {
            throw new IllegalStateException("final review reservation cannot change for the same plan");
        }
        finalReviewReservationKey = planKey;
        finalReviewReservedCalls = maximumCalls;
        return new FinalReviewReservation(planKey, maximumCalls);
    }

    /** Returns unused Sol/conflict capacity to the ordinary paid queue. */
    public static synchronized long releaseFinalReviewCapacity(String planKey) {
        if (finalReviewReservationKey == null) return 0;
        if (!Objects.equals(finalReviewReservationKey, planKey)) {
            throw new IllegalArgumentException("final review reservation owner does not match");
        }
        var released = finalReviewReservedCalls;
        finalReviewReservationKey = null;
        finalReviewReservedCalls = 0;
        refreshReviewReserveLimit();
        return released;
    }

    public static synchronized boolean stageOpen(Stage stage) {
        if (closed) return false;
        return switch (stage) {
            case ANALYSIS -> paidAnalysisOpen;
            case REVIEW -> paidAnalysisOpen && paidReviewOpen;
            default -> true;
        };
    }

    /** Allows only work that existed in the manifest immediately before analysis was opened. */
    public static synchronized void freezeAnalysisManifest(Set<String> pairKeys) {
        if (paidAnalysisOpen) {
            throw new IllegalStateException("paid analysis must be paused while its manifest is frozen");
        }
        frozenPairKeys = Set.copyOf(Objects.requireNonNull(pairKeys));
        frozenPairChannels = null;
    }

    /**
     * Freezes the exact paid-work channel of every pair. This richer manifest lets the live runner return
     * capacity that a completed construction channel cannot use, without guessing from work already dispatched.
     */
    public static synchronized void freezeAnalysisManifest(Map<String, PairChannel> pairChannels) {
        if (paidAnalysisOpen) {
            throw new IllegalStateException("paid analysis must be paused while its manifest is frozen");
        }
        Objects.requireNonNull(pairChannels, "pair channels must not be null");
        if (pairChannels.keySet().stream().anyMatch(key -> key == null || key.isBlank())
                || pairChannels.values().stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("frozen pair channels must be complete");
        }
        frozenPairChannels = Map.copyOf(pairChannels);
        frozenPairKeys = frozenPairChannels.keySet();
    }

    /**
     * Called only after proposition construction and open-endpoint hydration are complete. The reserve retained
     * for each channel is bounded by its exact frozen demand; every unused place becomes shared capacity and also
     * raises the search ceiling. No paid pair may have been dispatched before this transition.
     */
    public static synchronized ReservationRelease releaseUnusedReservations() {
        if (closed) throw new BenchmarkDispatchClosedException(stopReason);
        if (paidAnalysisOpen) {
            throw new IllegalStateException("unused reservations must be released before paid analysis opens");
        }
        if (frozenPairChannels == null) {
            throw new IllegalStateException("a channel-aware analysis manifest must be frozen before release");
        }
        if (pairAttempts != 0) {
            throw new IllegalStateException("unused reservations cannot be released after analysis dispatch");
        }
        var demand = new EnumMap<PairChannel, Long>(PairChannel.class);
        frozenPairChannels.values().forEach(channel -> demand.merge(channel, 1L, Long::sum));
        effectiveReservedPropositionUniquePairs =
                Math.min(limits.reservedPropositionUniquePairs(), demand.getOrDefault(PairChannel.PROPOSITION, 0L));
        effectiveReservedOpenEndpointUniquePairs =
                Math.min(limits.reservedOpenEndpointUniquePairs(), demand.getOrDefault(PairChannel.OPEN_ENDPOINT, 0L));
        releasedPropositionUniquePairs =
                limits.reservedPropositionUniquePairs() - effectiveReservedPropositionUniquePairs;
        releasedOpenEndpointUniquePairs =
                limits.reservedOpenEndpointUniquePairs() - effectiveReservedOpenEndpointUniquePairs;
        effectiveMaxSearchUniquePairs = Math.min(
                limits.maxUniquePairs(),
                safeAdd(
                        limits.maxSearchUniquePairs(),
                        safeAdd(releasedPropositionUniquePairs, releasedOpenEndpointUniquePairs)));
        if (releasedPropositionUniquePairs > 0) exhaustedAnalysisLimits.remove(AnalysisLimit.PROPOSITION_RESERVE);
        if (releasedOpenEndpointUniquePairs > 0) exhaustedAnalysisLimits.remove(AnalysisLimit.OPEN_ENDPOINT_RESERVE);
        if (effectiveMaxSearchUniquePairs > limits.maxSearchUniquePairs()) {
            exhaustedAnalysisLimits.remove(AnalysisLimit.SEARCH_UNIQUE_PAIR);
        }
        return new ReservationRelease(
                releasedPropositionUniquePairs,
                releasedOpenEndpointUniquePairs,
                effectiveMaxSearchUniquePairs,
                effectiveReservedPropositionUniquePairs,
                effectiveReservedOpenEndpointUniquePairs);
    }

    public static void admit() {
        admit(Stage.OTHER, 0);
    }

    /** Atomically reserves one non-analysis provider call. Analysis uses {@link #admitAnalysis(Map)}. */
    public static synchronized void admit(Stage stage, int pairWork) {
        if (pairWork != 0) {
            throw new IllegalArgumentException("analysis pair work requires stable keys");
        }
        requireOpen(stage);
        if (stage == Stage.FINAL_REVIEW) {
            if (finalReviewReservationKey != null && finalReviewReservedCalls > 0) finalReviewReservedCalls--;
        }
        if (history != null) reserveCall();
    }

    /**
     * Reserves one analysis provider call. A key is counted once by the unique-pair ceiling and
     * once per provider attempt by the attempt ceiling. A whole call that would cross an
     * applicable ceiling is deferred before provider dispatch. Schema repair calls pass an empty map.
     */
    public static synchronized void admitAnalysis(Map<String, PairChannel> pairWork) {
        Objects.requireNonNull(pairWork, "pairWork must not be null");
        requireOpen(Stage.ANALYSIS);
        var normalized = normalize(pairWork);
        requireFrozen(normalized);
        if (history == null) return;
        var capacity = capacity(
                normalized, history.uniquePairs, history.uniqueByChannel, pairAttempts, exhaustedAnalysisLimits);
        if (capacity.blockedLimit() != null) {
            exhaustedAnalysisLimits.add(capacity.blockedLimit());
            defer(capacity.blockedLimit().reason);
        }

        var newPairs = normalized.keySet().stream()
                .filter(key -> !history.uniquePairs.containsKey(key))
                .count();
        var newReviewReserve = newPairs * limits.reviewCallsPerPair();
        if (wouldExceed(
                calls + reservedReviewCalls() + finalReviewReservedCalls, 1 + newReviewReserve, limits.maxCalls())) {
            exhaustedAnalysisLimits.add(AnalysisLimit.REVIEW_CALL_RESERVE);
            defer(AnalysisLimit.REVIEW_CALL_RESERVE.reason);
        }

        reserveCall();
        pairAttempts += normalized.size();
        for (var entry : normalized.entrySet()) {
            if (history.uniquePairs.putIfAbsent(entry.getKey(), entry.getValue()) == null) {
                history.uniqueByChannel.merge(entry.getValue(), 1L, Long::sum);
                if (limits.reviewCallsPerPair() > 0) {
                    history.reviewReservations.put(entry.getKey(), limits.reviewCallsPerPair());
                }
            }
        }
        exhaustedAnalysisLimits.addAll(capacity.saturatedLimits());
    }

    /**
     * Chooses whole deterministic chunks in caller order. This is a non-reserving planning view;
     * the first chunk that would cross a ceiling is deferred and exhausts that capacity for
     * later chunks, while chunks using other reserved channels may still be selected.
     * The exact selected batch is reserved by {@link #admitAnalysis(Map)} immediately before dispatch.
     */
    public static synchronized AnalysisSelection selectAnalysisChunks(List<AnalysisChunk> chunks) {
        Objects.requireNonNull(chunks, "chunks must not be null");
        requireOpen(Stage.ANALYSIS);
        if (history == null) {
            var admitted = new LinkedHashSet<String>();
            for (var chunk : chunks) {
                Objects.requireNonNull(chunk, "analysis chunk must not be null");
                if (!admitted.add(chunk.key())) {
                    throw new IllegalArgumentException("duplicate analysis chunk key: " + chunk.key());
                }
                requireFrozen(normalize(chunk.pairWork()));
            }
            return new AnalysisSelection(Set.copyOf(admitted), Map.of());
        }
        var projectedPairs = new HashMap<>(history.uniquePairs);
        var projectedByChannel = new EnumMap<>(history.uniqueByChannel);
        var projectedAttempts = pairAttempts;
        var projectedReviewReserve = reservedReviewCalls();
        var projectedExhausted = exhaustedAnalysisLimits.isEmpty()
                ? EnumSet.noneOf(AnalysisLimit.class)
                : EnumSet.copyOf(exhaustedAnalysisLimits);
        var admitted = new LinkedHashSet<String>();
        var deferred = new LinkedHashMap<String, String>();
        for (var chunk : chunks) {
            Objects.requireNonNull(chunk, "analysis chunk must not be null");
            if (admitted.contains(chunk.key()) || deferred.containsKey(chunk.key())) {
                throw new IllegalArgumentException("duplicate analysis chunk key: " + chunk.key());
            }
            var normalized = normalize(chunk.pairWork());
            requireFrozen(normalized);
            var capacity =
                    capacity(normalized, projectedPairs, projectedByChannel, projectedAttempts, projectedExhausted);
            if (capacity.blockedLimit() != null) {
                projectedExhausted.add(capacity.blockedLimit());
                deferred.put(chunk.key(), capacity.blockedLimit().reason);
                continue;
            }
            var newPairs = normalized.keySet().stream()
                    .filter(key -> !projectedPairs.containsKey(key))
                    .count();
            var newReviewReserve = newPairs * limits.reviewCallsPerPair();
            if (wouldExceed(
                    calls + projectedReviewReserve + finalReviewReservedCalls,
                    1 + newReviewReserve,
                    limits.maxCalls())) {
                projectedExhausted.add(AnalysisLimit.REVIEW_CALL_RESERVE);
                deferred.put(chunk.key(), AnalysisLimit.REVIEW_CALL_RESERVE.reason);
                continue;
            }
            admitted.add(chunk.key());
            projectedReviewReserve += newReviewReserve;
            projectedAttempts += normalized.size();
            normalized.forEach((key, channel) -> {
                if (projectedPairs.putIfAbsent(key, channel) == null) {
                    projectedByChannel.merge(channel, 1L, Long::sum);
                }
            });
            projectedExhausted.addAll(capacity.saturatedLimits());
        }
        return new AnalysisSelection(Set.copyOf(admitted), Map.copyOf(deferred));
    }

    /** Releases the full-cycle reserve when Luna does not queue an independent review. */
    public static synchronized void releaseReviewReservation(String pairKey) {
        if (history == null || pairKey == null || pairKey.isBlank()) return;
        history.reviewReservations.remove(pairKey);
        refreshReviewReserveLimit();
    }

    /** Reserves the actual Terra/Sol call against the pair's previously protected full-cycle capacity. */
    public static synchronized void admitReview(String pairKey, String tier) {
        requireOpen(Stage.REVIEW);
        if (history == null) return;
        reserveCall();
        var dispatchKey = pairKey + "|" + tier;
        if (history.dispatchedReviewTiers.add(dispatchKey)) {
            history.reviewReservations.computeIfPresent(
                    pairKey, (key, remaining) -> remaining <= 1 ? null : remaining - 1);
        }
    }

    /** Terra returns unused Sol capacity unless a real conflict has queued Sol. */
    public static synchronized void completeReview(String pairKey, boolean solQueued) {
        if (history == null) return;
        if (!solQueued) history.reviewReservations.remove(pairKey);
        refreshReviewReserveLimit();
    }

    private static long reservedReviewCalls() {
        return history == null
                ? 0
                : history.reviewReservations.values().stream()
                        .mapToLong(Integer::longValue)
                        .sum();
    }

    private static void refreshReviewReserveLimit() {
        if (calls + reservedReviewCalls() + finalReviewReservedCalls < limits.maxCalls()) {
            exhaustedAnalysisLimits.remove(AnalysisLimit.REVIEW_CALL_RESERVE);
        }
    }

    /** Records provider-reported usage and prevents every later paid call after a ceiling is crossed. */
    public static synchronized void recordUsage(long input, long output) {
        if (input < 0 || output < 0) throw new IllegalArgumentException("token usage must not be negative");
        if (history == null) return;
        inputTokens += input;
        outputTokens += output;
        if (inputTokens > limits.maxInputTokens()) closeFor("INPUT_TOKEN_LIMIT");
        if (outputTokens > limits.maxOutputTokens()) closeFor("OUTPUT_TOKEN_LIMIT");
    }

    /** A paid response without provider token accounting invalidates the local-cost fallback. */
    public static synchronized void recordUnknownUsage() {
        if (history == null) return;
        usageAccountingComplete = false;
        if (limits.maxInputTokens() != Long.MAX_VALUE || limits.maxOutputTokens() != Long.MAX_VALUE) {
            closeFor("PROVIDER_TOKEN_USAGE_UNAVAILABLE");
        }
    }

    public static synchronized Snapshot snapshot() {
        var uniquePairs = history == null ? 0 : history.uniquePairs.size();
        var uniqueByChannel = history == null ? Map.<PairChannel, Long>of() : Map.copyOf(history.uniqueByChannel);
        return new Snapshot(
                closed,
                paidAnalysisOpen,
                paidReviewOpen,
                calls,
                uniquePairs,
                pairAttempts,
                uniqueByChannel,
                inputTokens,
                outputTokens,
                stopReason,
                frozenPairKeys == null ? null : frozenPairKeys.size(),
                Set.copyOf(exhaustedAnalysisLimits),
                effectiveMaxSearchUniquePairs,
                effectiveReservedPropositionUniquePairs,
                effectiveReservedOpenEndpointUniquePairs,
                releasedPropositionUniquePairs,
                releasedOpenEndpointUniquePairs,
                reservedReviewCalls(),
                finalReviewReservationKey,
                finalReviewReservedCalls,
                usageAccountingComplete);
    }

    private static void requireOpen(Stage stage) {
        if (closed) throw new BenchmarkDispatchClosedException(stopReason);
        if (stage == Stage.ANALYSIS && !paidAnalysisOpen) {
            throw new BenchmarkDispatchClosedException("PAID_ANALYSIS_NOT_OPEN");
        }
        if (stage == Stage.REVIEW && (!paidAnalysisOpen || !paidReviewOpen)) {
            throw new BenchmarkDispatchClosedException("PAID_REVIEW_NOT_OPEN");
        }
    }

    private static void reserveCall() {
        if (calls >= limits.maxCalls()) reject("CALL_LIMIT");
        calls++;
    }

    private static Map<String, PairChannel> normalize(Map<String, PairChannel> pairWork) {
        var normalized = new HashMap<String, PairChannel>();
        pairWork.forEach((key, channel) -> {
            if (key == null || key.isBlank()) throw new IllegalArgumentException("pair key must not be blank");
            normalized.put(key, Objects.requireNonNull(channel, "pair channel must not be null"));
        });
        return normalized;
    }

    private static void requireFrozen(Map<String, PairChannel> pairWork) {
        if (frozenPairKeys != null && !frozenPairKeys.containsAll(pairWork.keySet())) {
            reject("CANDIDATE_MANIFEST_DRIFT");
        }
        if (frozenPairChannels != null
                && pairWork.entrySet().stream()
                        .anyMatch(entry -> frozenPairChannels.get(entry.getKey()) != entry.getValue())) {
            reject("CANDIDATE_CHANNEL_DRIFT");
        }
    }

    private static Capacity capacity(
            Map<String, PairChannel> pairWork,
            Map<String, PairChannel> projectedPairs,
            Map<PairChannel, Long> projectedByChannel,
            long projectedAttempts,
            Set<AnalysisLimit> exhausted) {
        var additions = new EnumMap<PairChannel, Long>(PairChannel.class);
        for (var entry : pairWork.entrySet()) {
            if (!projectedPairs.containsKey(entry.getKey())) additions.merge(entry.getValue(), 1L, Long::sum);
        }
        var newUnique = additions.values().stream().mapToLong(Long::longValue).sum();
        var newSearch = additions.getOrDefault(PairChannel.SEARCH, 0L);
        var newNonOpen = newUnique - additions.getOrDefault(PairChannel.OPEN_ENDPOINT, 0L);
        var newNonProposition = newUnique - additions.getOrDefault(PairChannel.PROPOSITION, 0L);
        if (newUnique > 0 && exhausted.contains(AnalysisLimit.UNIQUE_PAIR)) {
            return Capacity.blocked(AnalysisLimit.UNIQUE_PAIR);
        }
        if (!pairWork.isEmpty() && exhausted.contains(AnalysisLimit.PAIR_ATTEMPT)) {
            return Capacity.blocked(AnalysisLimit.PAIR_ATTEMPT);
        }
        if (newSearch > 0 && exhausted.contains(AnalysisLimit.SEARCH_UNIQUE_PAIR)) {
            return Capacity.blocked(AnalysisLimit.SEARCH_UNIQUE_PAIR);
        }
        if (projectedPairs.size() + newUnique > limits.maxUniquePairs()) {
            return Capacity.blocked(AnalysisLimit.UNIQUE_PAIR);
        }
        if (wouldExceed(projectedAttempts, pairWork.size(), limits.maxPairAttempts())) {
            return Capacity.blocked(AnalysisLimit.PAIR_ATTEMPT);
        }
        var search = projectedByChannel.getOrDefault(PairChannel.SEARCH, 0L) + newSearch;
        if (search > effectiveMaxSearchUniquePairs) {
            return Capacity.blocked(AnalysisLimit.SEARCH_UNIQUE_PAIR);
        }
        var open = projectedByChannel.getOrDefault(PairChannel.OPEN_ENDPOINT, 0L);
        var projectedOpen = open + additions.getOrDefault(PairChannel.OPEN_ENDPOINT, 0L);
        var nonOpen = projectedPairs.size() - open + newNonOpen;
        var remainingOpenReserve = Math.max(0, effectiveReservedOpenEndpointUniquePairs - projectedOpen);
        if (nonOpen > limits.maxUniquePairs() - remainingOpenReserve) {
            return Capacity.blocked(AnalysisLimit.OPEN_ENDPOINT_RESERVE);
        }
        var proposition = projectedByChannel.getOrDefault(PairChannel.PROPOSITION, 0L);
        var projectedProposition = proposition + additions.getOrDefault(PairChannel.PROPOSITION, 0L);
        var nonProposition = projectedPairs.size() - proposition + newNonProposition;
        var remainingPropositionReserve = Math.max(0, effectiveReservedPropositionUniquePairs - projectedProposition);
        if (nonProposition > limits.maxUniquePairs() - remainingPropositionReserve) {
            return Capacity.blocked(AnalysisLimit.PROPOSITION_RESERVE);
        }

        var saturated = EnumSet.noneOf(AnalysisLimit.class);
        if (newUnique > 0 && projectedPairs.size() + newUnique == limits.maxUniquePairs()) {
            saturated.add(AnalysisLimit.UNIQUE_PAIR);
        }
        if (!pairWork.isEmpty() && projectedAttempts + pairWork.size() == limits.maxPairAttempts()) {
            saturated.add(AnalysisLimit.PAIR_ATTEMPT);
        }
        if (newSearch > 0 && search == effectiveMaxSearchUniquePairs) {
            saturated.add(AnalysisLimit.SEARCH_UNIQUE_PAIR);
        }
        if (newNonOpen > 0 && nonOpen == limits.maxUniquePairs() - remainingOpenReserve) {
            saturated.add(AnalysisLimit.OPEN_ENDPOINT_RESERVE);
        }
        if (newNonProposition > 0 && nonProposition == limits.maxUniquePairs() - remainingPropositionReserve) {
            saturated.add(AnalysisLimit.PROPOSITION_RESERVE);
        }
        return new Capacity(null, Set.copyOf(saturated));
    }

    private static boolean wouldExceed(long current, long addition, long maximum) {
        return addition > maximum || current > maximum - addition;
    }

    private static long safeAdd(long left, long right) {
        return right > Long.MAX_VALUE - left ? Long.MAX_VALUE : left + right;
    }

    private static void reject(String reason) {
        closeFor(reason);
        throw new BenchmarkDispatchClosedException(reason);
    }

    private static void defer(String reason) {
        throw new BenchmarkDispatchDeferredException(reason);
    }

    private static void closeFor(String reason) {
        closed = true;
        paidAnalysisOpen = false;
        paidReviewOpen = false;
        if (stopReason == null) stopReason = reason;
    }

    public enum Stage {
        EXTRACTION,
        EMBEDDING,
        ANALYSIS,
        REVIEW,
        FINAL_REVIEW,
        OTHER;
    }

    public enum PairChannel {
        SEARCH,
        PROPOSITION,
        OPEN_ENDPOINT
    }

    public enum AnalysisLimit {
        UNIQUE_PAIR("UNIQUE_PAIR_LIMIT"),
        PAIR_ATTEMPT("PAIR_ATTEMPT_LIMIT"),
        SEARCH_UNIQUE_PAIR("SEARCH_UNIQUE_PAIR_LIMIT"),
        OPEN_ENDPOINT_RESERVE("OPEN_ENDPOINT_RESERVE"),
        PROPOSITION_RESERVE("PROPOSITION_RESERVE"),
        REVIEW_CALL_RESERVE("REVIEW_CALL_RESERVE");

        private final String reason;

        AnalysisLimit(String reason) {
            this.reason = reason;
        }
    }

    private record Capacity(AnalysisLimit blockedLimit, Set<AnalysisLimit> saturatedLimits) {
        static Capacity blocked(AnalysisLimit limit) {
            return new Capacity(limit, Set.of());
        }
    }

    public record AnalysisChunk(String key, Map<String, PairChannel> pairWork) {
        public AnalysisChunk {
            if (key == null || key.isBlank()) throw new IllegalArgumentException("chunk key must not be blank");
            pairWork = Map.copyOf(pairWork);
        }
    }

    public record AnalysisSelection(Set<String> admittedChunkKeys, Map<String, String> deferredReasons) {}

    public record ReservationRelease(
            long propositionReleased,
            long openEndpointReleased,
            long effectiveMaxSearchUniquePairs,
            long retainedPropositionReserve,
            long retainedOpenEndpointReserve) {}

    public record FinalReviewReservation(String planKey, long maximumCalls) {}

    public record Limits(
            long maxCalls,
            long maxUniquePairs,
            long maxPairAttempts,
            long maxSearchUniquePairs,
            long reservedPropositionUniquePairs,
            long reservedOpenEndpointUniquePairs,
            long maxInputTokens,
            long maxOutputTokens,
            int reviewCallsPerPair) {
        public Limits {
            if (maxCalls <= 0
                    || maxUniquePairs <= 0
                    || maxPairAttempts <= 0
                    || maxSearchUniquePairs <= 0
                    || reservedPropositionUniquePairs < 0
                    || reservedOpenEndpointUniquePairs < 0
                    || maxInputTokens <= 0
                    || maxOutputTokens <= 0
                    || reviewCallsPerPair < 0) {
                throw new IllegalArgumentException("benchmark limits must be positive");
            }
            if (maxSearchUniquePairs + reservedPropositionUniquePairs + reservedOpenEndpointUniquePairs
                    > maxUniquePairs) {
                throw new IllegalArgumentException("search cap and reserved pair capacity exceed maxUniquePairs");
            }
        }

        public Limits(
                long maxCalls,
                long maxUniquePairs,
                long maxPairAttempts,
                long maxSearchUniquePairs,
                long reservedPropositionUniquePairs,
                long reservedOpenEndpointUniquePairs,
                long maxInputTokens,
                long maxOutputTokens) {
            this(
                    maxCalls,
                    maxUniquePairs,
                    maxPairAttempts,
                    maxSearchUniquePairs,
                    reservedPropositionUniquePairs,
                    reservedOpenEndpointUniquePairs,
                    maxInputTokens,
                    maxOutputTokens,
                    0);
        }

        static Limits unlimited() {
            return new Limits(
                    Long.MAX_VALUE,
                    Long.MAX_VALUE,
                    Long.MAX_VALUE,
                    Long.MAX_VALUE,
                    0,
                    0,
                    Long.MAX_VALUE,
                    Long.MAX_VALUE,
                    0);
        }
    }

    public record Snapshot(
            boolean closed,
            boolean paidAnalysisOpen,
            boolean paidReviewOpen,
            long calls,
            long uniqueAnalysisPairs,
            long analysisPairAttempts,
            Map<PairChannel, Long> uniquePairsByChannel,
            long inputTokens,
            long outputTokens,
            String stopReason,
            Integer frozenManifestPairs,
            Set<AnalysisLimit> exhaustedAnalysisLimits,
            long effectiveMaxSearchUniquePairs,
            long effectiveReservedPropositionUniquePairs,
            long effectiveReservedOpenEndpointUniquePairs,
            long releasedPropositionUniquePairs,
            long releasedOpenEndpointUniquePairs,
            long reservedReviewCalls,
            String finalReviewReservationKey,
            long finalReviewReservedCalls,
            boolean usageAccountingComplete) {}

    public static final class BenchmarkDispatchClosedException extends RuntimeException {
        public BenchmarkDispatchClosedException() {
            this(null);
        }

        public BenchmarkDispatchClosedException(String reason) {
            super(
                    reason == null
                            ? "benchmark paid dispatch is closed"
                            : "benchmark paid dispatch is closed: " + reason);
        }
    }

    /** Local analysis-capacity refusal; reviews and other channels remain open. */
    public static final class BenchmarkDispatchDeferredException extends RuntimeException {
        private final String reason;

        public BenchmarkDispatchDeferredException(String reason) {
            super("benchmark analysis dispatch deferred: " + reason);
            this.reason = reason;
        }

        public String reason() {
            return reason;
        }
    }
}
