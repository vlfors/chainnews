package dev.vlfors.chainnews.candidates.internal.application.port;

import dev.vlfors.chainnews.candidates.internal.domain.CausalSignature;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Stored impact and exposure signatures. Generation happens outside the candidate transaction. */
public interface ImpactSignatureStore {
    Optional<CausalSignature> exposure(UUID eventId);

    List<CausalSignature> overlapping(CausalSignature exposure, int limit);

    void save(CausalSignature signature);

    void enqueue(UUID eventId, CausalSignature.Role role, String factsFingerprint);

    List<Job> claim(int limit);

    boolean complete(UUID eventId, CausalSignature.Role role, String factsFingerprint);

    /**
     * Stores SUCCESS, RETRY, FAILED or BUDGET_BLOCKED for the claimed fingerprint.
     * A row whose fingerprint has already moved on is left untouched.
     */
    boolean finish(UUID eventId, CausalSignature.Role role, String factsFingerprint, String status);

    List<UUID> exposureTargets(CausalSignature impact, int limit);

    record Job(UUID eventId, CausalSignature.Role role, String factsFingerprint, int attemptCount) {}
}
