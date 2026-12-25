package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.application.port.AssessmentDetail;
import dev.vlfors.chainnews.validation.internal.application.scoring.SupportScorer;
import dev.vlfors.chainnews.validation.internal.application.verification.AssessmentVerifier;
import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.RevisionReason;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * REL-59 lexical revision. {@link #finalDecision} is still the definition of a final outcome.
 * {@link #reasons} is the deprecated explicit-claim comparison; v2 uses {@link MaterialRevision}.
 */
final class DecisionRevisionPolicy {
    private DecisionRevisionPolicy() {}

    static boolean finalDecision(CausalDecision decision) {
        return decision.outcome() == DecisionOutcome.ACCEPT || decision.outcome() == DecisionOutcome.REJECT;
    }

    /**
     * @deprecated Explicit-claim revision. {@link MaterialRevision} is the revision policy.
     * Empty when nothing justifies replacing {@code latest}; {@code before} is the analysis behind it.
     */
    @Deprecated
    static List<RevisionReason> reasons(CausalDecision latest, AssessmentDetail before, AssessmentDetail now) {
        var reasons = new ArrayList<RevisionReason>();
        if (!Objects.equals(fingerprint(before.source()), fingerprint(now.source()))
                || !Objects.equals(fingerprint(before.target()), fingerprint(now.target()))
                || !claimSources(before).containsAll(claimSources(now))) {
            reasons.add(RevisionReason.NEW_EVIDENCE);
        }
        if (!eventIds(before).containsAll(materialAlternativeEvents(now))) {
            reasons.add(RevisionReason.ALTERNATIVES_CHANGED);
        }
        if (!AssessmentVerifier.VERSION.equals(latest.verificationPolicyVersion())
                || !SupportScorer.VERSION.equals(latest.scoringPolicyVersion())
                || latest.authority() == CausalDecision.Authority.POLICY
                        && !CausalDecisionPolicy.VERSION.equals(latest.decisionPolicyVersion())
                || before.contractVersion() != now.contractVersion()
                || !Objects.equals(temporalPolicy(before), temporalPolicy(now))) {
            reasons.add(RevisionReason.RULES_CHANGED);
        }
        return List.copyOf(reasons);
    }

    private static String fingerprint(AssessmentDetail.EventSnapshot event) {
        return event == null ? null : event.factsFingerprint();
    }

    private static String temporalPolicy(AssessmentDetail detail) {
        return detail.temporal() == null ? null : detail.temporal().policyVersion();
    }

    /** Explicit relation claims by the article mention that states them (stable across re-analyses). */
    private static Set<String> claimSources(AssessmentDetail detail) {
        var result = new HashSet<String>();
        for (var item : detail.evidenceCatalog()) {
            if (item.explicitUnhedgedClaim()) {
                result.add(item.articleId() + ":" + item.mentionId());
            }
        }
        return result;
    }

    private static Set<UUID> eventIds(AssessmentDetail detail) {
        var result = new HashSet<UUID>();
        detail.evidenceCatalog().forEach(item -> {
            if (item.eventId() != null) result.add(item.eventId());
        });
        return result;
    }

    /** Events cited by alternatives the analysis rates COMPARABLE or HIGHER. */
    private static Set<UUID> materialAlternativeEvents(AssessmentDetail detail) {
        var byEvidence = new HashMap<String, UUID>();
        detail.evidenceCatalog().forEach(item -> {
            if (item.evidenceId() != null && item.eventId() != null) byEvidence.put(item.evidenceId(), item.eventId());
        });
        var result = new HashSet<UUID>();
        for (var alternative : detail.alternativeCauses()) {
            if (!"COMPARABLE".equals(alternative.relativePlausibility())
                    && !"HIGHER".equals(alternative.relativePlausibility())) continue;
            alternative.evidenceIds().forEach(id -> {
                var event = byEvidence.get(id);
                if (event != null) result.add(event);
            });
        }
        return result;
    }
}
