package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathRequest;

import java.util.List;

/** Bounded retrieval only; nominations are never causal verdicts. */
public interface MechanismPathNominator {
    List<CausalPathWorkStore.PathAlternative> nominate(CausalPathRequest request);
}
