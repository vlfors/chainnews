/**
 * Relation Hypothesis and Causal Decision Policy: registers stable hypotheses before analysis,
 * turns untrusted assessments into reproducible decisions and owns the accepted EventRelation
 * lifecycle in PostgreSQL. Never reads the graph projection.
 */
@ApplicationModule(
        displayName = "Causal Decision Policy",
        allowedDependencies = {
            "candidates :: active-target-sets",
            "causality :: analysis-results",
            "causality :: causal-paths",
            "causality :: runtime-manifest"
        })
package dev.vlfors.chainnews.validation;

import org.springframework.modulith.ApplicationModule;
