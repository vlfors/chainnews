package dev.vlfors.chainnews.candidates.internal.application.port;

import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CausalSignature;

/** Produces a signature outside a database transaction. Cost is decided by the caller. */
public interface ImpactSignatureGenerator {
    CausalSignature generate(CandidateEventFacts facts, CausalSignature.Role role);
}
