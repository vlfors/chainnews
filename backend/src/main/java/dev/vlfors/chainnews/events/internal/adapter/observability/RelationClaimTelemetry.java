package dev.vlfors.chainnews.events.internal.adapter.observability;

import dev.vlfors.chainnews.events.internal.application.extraction.RejectedRelationClaim;
import dev.vlfors.chainnews.events.internal.application.extraction.RelationClaim;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Set;

/**
 * Stage 6 relation-claim metrics (spec section 11). Labels are closed code sets; counters move
 * only after the surrounding transaction commits.
 */
@Component
public class RelationClaimTelemetry {
    private static final Set<String> REASONS = Set.of(
            "UNKNOWN_MENTION_KEY",
            "MENTION_REJECTED",
            "SELF_CLAIM",
            "INVALID_KIND",
            "INVALID_ATTRIBUTION",
            "MISSING_ATTRIBUTED_TO",
            "INVALID_CUE",
            "MISSING_FLAGS",
            "INVALID_MECHANISM",
            "INVALID_EVIDENCE",
            "UNKNOWN_SEGMENT",
            "INVALID_QUOTE",
            "QUOTE_NOT_IN_SEGMENT",
            "DUPLICATE",
            "TOO_MANY_CLAIMS",
            "NOT_AN_EXPLANATION",
            "INVALID_POLARITY");
    private static final Set<String> LINK_STATUSES = Set.of("ACTIVE", "REMOVED", "SELF_PAIR", "DEFERRED");

    private final MeterRegistry registry;

    public RelationClaimTelemetry(MeterRegistry registry) {
        this.registry = registry;
    }

    /** For adapters built outside Spring, such as focused adapter tests. */
    public static RelationClaimTelemetry detached() {
        return new RelationClaimTelemetry(new SimpleMeterRegistry());
    }

    public void extracted(List<RelationClaim> claims, List<RejectedRelationClaim> rejected) {
        afterCommit(() -> {
            claims.forEach(claim -> counter(
                            "relation_claims_extracted",
                            "kind",
                            kindLabel(claim),
                            "attribution",
                            claim.attribution().name())
                    .increment());
            rejected.forEach(claim -> counter(
                            "relation_claims_rejected",
                            "reason",
                            REASONS.contains(claim.reason()) ? claim.reason() : "OTHER")
                    .increment());
        });
    }

    /** One Event-level link reached {@code status}: ACTIVE, REMOVED, SELF_PAIR or DEFERRED. */
    public void link(String status) {
        afterCommit(() -> counter("relation_claim_links", "status", LINK_STATUSES.contains(status) ? status : "OTHER")
                .increment());
    }

    private static String kindLabel(RelationClaim claim) {
        if (claim.contractVersion() == RelationClaim.PROPOSITION_CONTRACT) {
            return "PROPOSITION_" + claim.polarity().name();
        }
        return claim.kind().name();
    }

    private Counter counter(String name, String... tags) {
        return Counter.builder(name).tags(tags).register(registry);
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }
}
