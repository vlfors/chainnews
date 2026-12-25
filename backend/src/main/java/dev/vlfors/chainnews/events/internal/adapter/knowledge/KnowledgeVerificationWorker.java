package dev.vlfors.chainnews.events.internal.adapter.knowledge;

import dev.vlfors.chainnews.events.internal.application.knowledge.VerifyKnowledgeHypothesis;
import dev.vlfors.chainnews.events.internal.application.port.KnowledgeHypothesisLedger;
import dev.vlfors.chainnews.events.internal.application.port.KnowledgeVerifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;

@Component
@ConditionalOnBean(KnowledgeVerifier.class)
@ConditionalOnProperty(prefix = "chainnews.events", name = "knowledge-hypotheses-enabled", havingValue = "true")
class KnowledgeVerificationWorker {
    private final VerifyKnowledgeHypothesis workflow;

    KnowledgeVerificationWorker(KnowledgeHypothesisLedger ledger, KnowledgeVerifier verifier) {
        workflow = new VerifyKnowledgeHypothesis(
                ledger, verifier, Clock.systemUTC(), Duration.ofMinutes(2), Duration.ofSeconds(30));
    }

    @Scheduled(fixedDelayString = "${chainnews.events.knowledge-verification-delay:PT5S}")
    void run() {
        workflow.runOnce();
    }
}
