package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.OpenAssessmentVerification;
import dev.vlfors.chainnews.causality.analysisresults.PropositionAwareDossier;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderCall;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface OpenHypothesisWorkStore {
    Optional<ClaimedWork> claim(Instant now, Duration lease);

    boolean executable(ClaimedWork work);

    void markProviderDispatched(ClaimedWork work, Instant dispatchedAt);

    default void completeAnalysis(
            ClaimedWork work,
            UUID analysisId,
            String inputFingerprint,
            CausalAssessment assessment,
            ProviderCall providerCall,
            PropositionAwareDossier dossier,
            OpenAssessmentVerification verification,
            Instant completedAt) {
        completeAnalysis(
                work, analysisId, inputFingerprint, assessment, providerCall, dossier, verification, null, completedAt);
    }

    void completeAnalysis(
            ClaimedWork work,
            UUID analysisId,
            String inputFingerprint,
            CausalAssessment assessment,
            ProviderCall providerCall,
            PropositionAwareDossier dossier,
            OpenAssessmentVerification verification,
            FinalAdjudication lunaVerdict,
            Instant completedAt);

    void completeWithoutAnalysis(ClaimedWork work, String completionCode, Instant completedAt);

    /** Moves unclaimed paid work out of the runnable queue while no paid run is active. */
    default int blockReady(String reason, Instant now) {
        return 0;
    }

    /** Restores work paused by a previous paid window without consuming a technical attempt. */
    default int resumeBudgetBlocked(Instant now) {
        return 0;
    }

    /** Releases locally quota-blocked work without consuming its technical retry budget. */
    void defer(ClaimedWork work, String reason, Instant now, Duration retryDelay);

    void fail(ClaimedWork work, String errorCode, Instant now, Duration retryDelay, int maxAttempts);

    record ClaimedWork(
            UUID hypothesisId,
            long hypothesisVersion,
            Action action,
            String paidWorkKey,
            int attemptCount,
            UUID claimToken,
            CausalHypothesisSnapshot snapshot) {}

    enum Action {
        ANALYZE,
        RECONCILE
    }
}
