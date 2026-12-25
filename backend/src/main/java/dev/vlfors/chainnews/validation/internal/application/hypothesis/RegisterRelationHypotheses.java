package dev.vlfors.chainnews.validation.internal.application.hypothesis;

import dev.vlfors.chainnews.validation.internal.application.ValidationContractException;
import dev.vlfors.chainnews.validation.internal.application.port.ActiveCandidateTargetSetBootstrapReader;
import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.application.port.RelationHypothesisBindingPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.RelationDecisionPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationClock;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTargetSet;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTelemetry;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTransactions;
import dev.vlfors.chainnews.validation.internal.domain.CandidateDiscovery;
import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.DiscoveryChannel;
import dev.vlfors.chainnews.validation.internal.domain.EventRelation;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisIdentity;
import dev.vlfors.chainnews.validation.internal.domain.RelationHypothesis;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;

import java.util.Objects;
import java.util.UUID;

/**
 * Pre-assessment registry: every selected directed pair of an authoritative target set gets a
 * stable hypothesis, an idempotent discovery and, for a new discovery, the binding event for
 * causality, all in the transaction of the inbox record. Online manifests and the bootstrap export
 * share this path, so they produce the same hypotheses and bindings. Candidate invalidation is not
 * an input: it never changes a hypothesis or relation.
 */
public final class RegisterRelationHypotheses {
    public enum Outcome {
        REGISTERED,
        DUPLICATE
    }

    private static final UUID BOOTSTRAP_NAMESPACE = UUID.fromString("0f8e2d4c-6a1b-4e3f-9d7c-5b2a8e1f4c60");
    private static final int BOOTSTRAP_PAGE = 250;

    private final CausalDecisionStore store;
    private final RelationHypothesisBindingPublisher publisher;
    private final ValidationTransactions transactions;
    private final ValidationClock clock;
    private final ValidationTelemetry telemetry;
    private final RelationDecisionPublisher decisionPublisher;

    public RegisterRelationHypotheses(
            CausalDecisionStore store,
            RelationHypothesisBindingPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock,
            ValidationTelemetry telemetry) {
        this(store, publisher, transactions, clock, telemetry, new RelationDecisionPublisher() {
            @Override
            public void decisionCompleted(CausalDecision d, RelationHypothesis h, EventRelation r, UUID c) {}

            @Override
            public void relationChanged(RelationLifecycle.Change c, EventRelation r, UUID correlation) {}

            @Override
            public void relationRejected(CausalDecision d, RelationHypothesis h, UUID c) {}
        });
    }

    public RegisterRelationHypotheses(
            CausalDecisionStore store,
            RelationHypothesisBindingPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock,
            ValidationTelemetry telemetry,
            RelationDecisionPublisher decisionPublisher) {
        this.store = Objects.requireNonNull(store);
        this.publisher = Objects.requireNonNull(publisher);
        this.transactions = Objects.requireNonNull(transactions);
        this.clock = Objects.requireNonNull(clock);
        this.telemetry = Objects.requireNonNull(telemetry);
        this.decisionPublisher = Objects.requireNonNull(decisionPublisher);
    }

    public Outcome register(ValidationTargetSet targetSet) {
        if (targetSet.messageId() == null) throw new ValidationContractException("target-set messageId is required");
        var outcome = transactions.inTransaction(() -> {
            var now = clock.now();
            if (!store.acceptMessage(targetSet.messageId(), "CANDIDATE_TARGET_SET", now)) return Outcome.DUPLICATE;
            for (var pair : targetSet.pairs()) {
                HypothesisIdentity identity;
                CandidateDiscovery discovery;
                try {
                    identity = HypothesisIdentity.influence(pair.sourceEventId(), targetSet.targetEventId());
                    discovery = new CandidateDiscovery(
                            pair.candidateId(),
                            pair.lifecycleVersion(),
                            pair.evaluationFingerprint(),
                            targetSet.runId(),
                            targetSet.targetGeneration(),
                            pair.origin(),
                            pair.channels().stream()
                                    .map(channel -> new DiscoveryChannel(
                                            channel.channel(),
                                            channel.channelVersion(),
                                            channel.rank(),
                                            new DiscoveryChannel.ScoreComponents(
                                                    channel.scoreComponents().score(),
                                                    channel.scoreComponents().temporalProximityScore(),
                                                    channel.scoreComponents().entityOverlapScore(),
                                                    channel.scoreComponents().typeCompatibilityScore(),
                                                    channel.scoreComponents().sharedEntityCount(),
                                                    channel.scoreComponents().timeDistanceSeconds()),
                                            channel.quotaDecision(),
                                            channel.reasonCodes(),
                                            channel.materialFingerprint()))
                                    .toList(),
                            pair.materialFingerprint());
                } catch (IllegalArgumentException | NullPointerException invalid) {
                    throw new ValidationContractException("invalid candidate target-set pair");
                }
                var registration = store.registerDiscovery(identity, discovery, now);
                telemetry.hypothesis(
                        registration.hypothesisCreated()
                                ? "CREATED"
                                : registration.discoveryCreated() ? "DISCOVERED" : "DUPLICATE");
                if (registration.discoveryCreated()) {
                    publisher.registered(
                            registration.hypothesisId(),
                            identity,
                            discovery,
                            targetSet.correlationId(),
                            targetSet.messageId(),
                            now);
                }
                if (registration.materialChanged()) {
                    var revocation = store.revokeForMaterialChange(registration.hypothesisId(), now);
                    if (revocation.version() != null) {
                        decisionPublisher.relationChanged(
                                revocation.change(), revocation.version(), targetSet.correlationId());
                    }
                }
            }
            return Outcome.REGISTERED;
        });
        telemetry.inbox("TARGET_SET_" + outcome);
        return outcome;
    }

    /**
     * Pages the active target sets once with deterministic message ids, so a repeated bootstrap and
     * the online manifests converge on the same discoveries and bindings. A permanent contract error
     * of one target set is counted and skipped.
     */
    public void bootstrap(ActiveCandidateTargetSetBootstrapReader reader) {
        if (store.bootstrapCompleted()) return;
        String cursor = null;
        do {
            var page = reader.readAfter(cursor, BOOTSTRAP_PAGE);
            for (var targetSet : page.items()) {
                try {
                    register(new ValidationTargetSet(
                            bootstrapMessageId(targetSet),
                            targetSet.runId(),
                            targetSet.targetGeneration(),
                            targetSet.targetEventId(),
                            targetSet.pairs(),
                            targetSet.correlationId(),
                            targetSet.causationId()));
                } catch (ValidationContractException rejected) {
                    telemetry.inbox("TARGET_SET_REJECTED");
                }
            }
            cursor = page.nextCursor();
        } while (cursor != null);
        transactions.inTransaction(() -> {
            store.markBootstrapCompleted(clock.now());
            return null;
        });
    }

    static UUID bootstrapMessageId(ValidationTargetSet targetSet) {
        return ValidationFingerprint.uuidV5(
                BOOTSTRAP_NAMESPACE,
                "validation-bootstrap-v1|" + targetSet.targetEventId() + "|" + targetSet.runId() + "|"
                        + targetSet.targetGeneration());
    }
}
