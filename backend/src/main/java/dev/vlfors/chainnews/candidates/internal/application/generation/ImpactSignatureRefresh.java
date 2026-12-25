package dev.vlfors.chainnews.candidates.internal.application.generation;

import dev.vlfors.chainnews.candidates.internal.application.port.ImpactSignatureGenerator;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CausalSignature;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** REL-79: one signature decision. Identical facts and a completed job are reused with no generator call. */
public final class ImpactSignatureRefresh {
    private ImpactSignatureRefresh() {}

    public record Outcome(boolean generated, CausalSignature signature) {}

    public static Optional<Outcome> decide(
            CandidateEventFacts facts,
            CausalSignature.Role role,
            String storedFingerprint,
            String storedStatus,
            ImpactSignatureGenerator generator,
            double dailyBudgetUsd) {
        if (ImpactSignatureJobs.decide(
                        storedFingerprint,
                        storedStatus,
                        ImpactOntology.jobFingerprint(facts.fingerprint().value()))
                == ImpactSignatureJobs.Decision.SKIP) {
            return Optional.empty();
        }
        ImpactSignatureBudget.admit(0, dailyBudgetUsd, 0);
        return Optional.of(new Outcome(true, generator.generate(facts, role)));
    }

    /** An exposure change dirties its own target. An impact change dirties only overlapping exposure targets. */
    public static Set<UUID> affected(CausalSignature signature, List<UUID> overlappingExposureTargets) {
        if (signature.role() == CausalSignature.Role.EXPOSURE) return Set.of(signature.eventId());
        return Set.copyOf(overlappingExposureTargets);
    }
}
