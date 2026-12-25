package dev.vlfors.chainnews.events.internal.application.knowledge;

import dev.vlfors.chainnews.events.knowledgehypotheses.KnowledgeHypothesis;
import dev.vlfors.chainnews.events.internal.application.port.KnowledgeHypothesisLedger;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;

@Service
@ConditionalOnProperty(prefix = "chainnews.events", name = "knowledge-hypotheses-enabled", havingValue = "true")
public class ManageKnowledgeHypotheses {
    private final KnowledgeHypothesisLedger ledger;

    public ManageKnowledgeHypotheses(KnowledgeHypothesisLedger ledger) {
        this.ledger = ledger;
    }

    public KnowledgeHypothesisLedger.AppendOutcome propose(
            KnowledgeHypothesis proposal, UUID correlationId, UUID causationId) {
        if (proposal.status() != KnowledgeHypothesis.Status.PROPOSED) {
            throw new IllegalArgumentException("initial hypothesis must be PROPOSED");
        }
        return ledger.append(proposal, correlationId, causationId);
    }

    public KnowledgeHypothesisLedger.AppendOutcome queue(
            UUID hypothesisId, Instant at, UUID correlationId, UUID causationId) {
        var queued = ledger.find(hypothesisId).orElseThrow().queue(at);
        return ledger.append(queued, correlationId, causationId);
    }

    public KnowledgeHypothesisLedger.AppendOutcome correct(
            UUID hypothesisId,
            String objectLabel,
            UUID objectCandidateId,
            String inputFingerprint,
            String verificationHint,
            Instant at,
            UUID correlationId,
            UUID causationId) {
        var corrected = ledger.find(hypothesisId)
                .orElseThrow()
                .correct(objectLabel, objectCandidateId, inputFingerprint, verificationHint, at);
        return ledger.append(corrected, correlationId, causationId);
    }
}
