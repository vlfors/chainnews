/**
 * Retrieves and ranks plausible causal candidates without deciding causality.
 */
@ApplicationModule(
        displayName = "Candidate Search",
        allowedDependencies = {
            "events :: candidate-facts",
            "events :: relation-claims",
            "events :: event-assignments",
            "events :: causal-endpoints",
            "events :: knowledge-hypotheses"
        })
package dev.vlfors.chainnews.candidates;

import org.springframework.modulith.ApplicationModule;
