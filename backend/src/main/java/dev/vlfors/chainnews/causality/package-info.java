/**
 * Produces structured, untrusted causal assessments from candidate event pairs.
 * Never accepts relations and never writes the graph projection.
 */
@ApplicationModule(
        displayName = "Causal Analysis",
        allowedDependencies = {
            "events :: causal-analysis-context",
            "candidates :: active-target-sets",
            "candidates :: target-refresh",
            "events :: causal-endpoints",
            "llmbudget :: admission"
        })
package dev.vlfors.chainnews.causality;

import org.springframework.modulith.ApplicationModule;
