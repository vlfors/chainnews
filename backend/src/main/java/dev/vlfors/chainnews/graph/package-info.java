/** Rebuildable Neo4j projection. PostgreSQL remains the sole source of truth. */
@ApplicationModule(
        displayName = "Graph Projection",
        allowedDependencies = {
            "events :: graph-projection",
            "validation :: accepted-relations",
            "validation :: hypotheses",
            "causality :: model-reviews",
            "events :: causal-analysis-context"
        })
package dev.vlfors.chainnews.graph;

import org.springframework.modulith.ApplicationModule;
