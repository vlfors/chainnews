package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.causalcontext.RelationClaimEvidenceSet;
import dev.vlfors.chainnews.events.internal.application.port.EventRelationClaimLinkRefresher;
import dev.vlfors.chainnews.events.relationclaims.EventRelationClaimLinkChanged;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModulithArchitectureTest {

    private static final Set<String> EXPECTED_MODULES =
            Set.of("candidates", "causality", "events", "graph", "ingestion", "llmbudget", "query", "validation");

    private final ApplicationModules modules = ApplicationModules.of(ChainNewsApplication.class);

    @Test
    void verifiesModuleBoundaries() {
        modules.verify();
    }

    @Test
    void eventsExposeRelationClaimsAndClaimEvidenceThroughNamedInterfaces() {
        var events = modules.getModuleByName("events").orElseThrow();

        var relationClaims =
                events.getNamedInterfaces().getByName("relation-claims").orElseThrow();
        var causalContext =
                events.getNamedInterfaces().getByName("causal-analysis-context").orElseThrow();

        assertTrue(relationClaims.contains(EventRelationClaimLinkChanged.class));
        assertTrue(causalContext.contains(RelationClaimEvidenceSet.class));
        assertFalse(relationClaims.contains(EventRelationClaimLinkRefresher.class));
    }

    @Test
    void containsExactlyTheExpectedModules() {
        var actualModules = modules.stream()
                .map(module -> module.getIdentifier().toString())
                .collect(Collectors.toSet());

        assertEquals(EXPECTED_MODULES, actualModules);
    }
}
