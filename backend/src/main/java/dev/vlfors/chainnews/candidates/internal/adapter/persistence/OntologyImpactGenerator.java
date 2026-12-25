package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.application.generation.ImpactOntology;
import dev.vlfors.chainnews.candidates.internal.application.generation.ImpactSignaturePlanner;
import dev.vlfors.chainnews.candidates.internal.application.port.ImpactSignatureGenerator;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CausalSignature;
import org.springframework.stereotype.Component;

/** {@link ImpactOntology} classes. Article cosine is not a class. */
@Component
class OntologyImpactGenerator implements ImpactSignatureGenerator {
    @Override
    public CausalSignature generate(CandidateEventFacts event, CausalSignature.Role role) {
        return ImpactSignaturePlanner.plan(event, role, ImpactOntology.classes(event, role));
    }
}
