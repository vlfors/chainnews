package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.application.port.ActiveCandidateTargetSetBootstrapReader;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTransactions;
import dev.vlfors.chainnews.causality.internal.domain.TargetAnalysisGroup;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

/**
 * Single inbox/upsert path for online manifests, lifecycle messages and the bootstrap export.
 * Manifests are ordered only by {@code targetGeneration}; physical delivery order is irrelevant.
 */
public final class RegisterCandidateInput {
    public static final int CONSUMER_CONTRACT_VERSION = 1;
    private static final UUID BOOTSTRAP_NAMESPACE = UUID.fromString("7d3f1c52-8b9e-4b7a-9a43-0c0f5e6a2b11");
    private static final int BOOTSTRAP_PAGE = 250;

    private final CausalAnalysisStore store;
    private final CausalityTransactions transactions;
    private final CausalityClock clock;
    private final CausalityTelemetry telemetry;

    public RegisterCandidateInput(
            CausalAnalysisStore store,
            CausalityTransactions transactions,
            CausalityClock clock,
            CausalityTelemetry telemetry) {
        this.store = store;
        this.transactions = transactions;
        this.clock = clock;
        this.telemetry = telemetry;
    }

    public CausalAnalysisStore.ManifestOutcome manifest(TargetAnalysisGroup group, GroupOrigin origin, UUID messageId) {
        var outcome = transactions.inTransaction(() -> store.registerManifest(group, origin, messageId, clock.now()));
        telemetry.manifest(outcome.name());
        return outcome;
    }

    /** Pre-assessment binding from validation; a pair becomes ready for analysis only after it. */
    public CausalAnalysisStore.BindingOutcome binding(HypothesisBinding binding, UUID messageId) {
        var outcome = transactions.inTransaction(() -> store.registerBinding(binding, messageId, clock.now()));
        telemetry.binding(outcome.name());
        return outcome;
    }

    public CausalAnalysisStore.LifecycleOutcome lifecycle(LifecycleChange change, UUID messageId) {
        var outcome = transactions.inTransaction(() -> store.registerLifecycle(change, messageId, clock.now()));
        telemetry.lifecycleMessage(change.type() + ":" + outcome);
        return outcome;
    }

    /**
     * Pages the active target sets once; repeated runs are idempotent through semantic keys. A
     * permanent contract error of one target set is the bootstrap analogue of a DLT record: it
     * is counted and skipped instead of stopping the start of the application.
     */
    public void bootstrap(ActiveCandidateTargetSetBootstrapReader reader) {
        if (store.bootstrapCompleted()) return;
        String cursor = null;
        do {
            var page = reader.readAfter(cursor, BOOTSTRAP_PAGE);
            for (var group : page.groups()) {
                try {
                    manifest(group, GroupOrigin.BACKFILL, bootstrapMessageId(group));
                } catch (CausalityContractException rejected) {
                    telemetry.manifest("REJECTED");
                }
            }
            cursor = page.nextCursor();
        } while (cursor != null);
        transactions.run(() -> store.markBootstrapCompleted(clock.now()));
    }

    /** Deterministic UUIDv5 of {@code (consumerContractVersion, targetId, runId, selectedSetFingerprint)}. */
    public static UUID bootstrapMessageId(TargetAnalysisGroup group) {
        return uuidV5(
                BOOTSTRAP_NAMESPACE,
                CONSUMER_CONTRACT_VERSION + "|" + group.targetEventId() + "|" + group.runId() + "|"
                        + group.selectedSetFingerprint());
    }

    static UUID uuidV5(UUID namespace, String name) {
        try {
            var digest = MessageDigest.getInstance("SHA-1");
            digest.update(ByteBuffer.allocate(16)
                    .putLong(namespace.getMostSignificantBits())
                    .putLong(namespace.getLeastSignificantBits())
                    .array());
            var hash = digest.digest(name.getBytes(StandardCharsets.UTF_8));
            hash[6] = (byte) ((hash[6] & 0x0f) | 0x50);
            hash[8] = (byte) ((hash[8] & 0x3f) | 0x80);
            var buffer = ByteBuffer.wrap(hash, 0, 16);
            return new UUID(buffer.getLong(), buffer.getLong());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
