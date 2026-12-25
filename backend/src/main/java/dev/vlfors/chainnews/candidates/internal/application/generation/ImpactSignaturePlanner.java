package dev.vlfors.chainnews.candidates.internal.application.generation;

import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CausalSignature;

import java.util.List;

/**
 * REL-72: builds a signature from already stored facts and the classes supplied by the
 * generator. It does not call a provider and does not read the database.
 */
public final class ImpactSignaturePlanner {
    private ImpactSignaturePlanner() {}

    public static CausalSignature plan(CandidateEventFacts facts, CausalSignature.Role role, List<String> classes) {
        return new CausalSignature(
                facts.eventId(),
                role,
                ImpactOntology.generatorVersion(),
                classes,
                "UNKNOWN",
                List.of(),
                "UNKNOWN",
                facts.fingerprint().value());
    }
}
