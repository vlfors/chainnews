/** Public, read-only queries over published events and causal chains. */
@ApplicationModule(
        displayName = "Causal Graph Query",
        allowedDependencies = {"events :: query-views", "events :: candidate-facts", "validation :: accepted-relations"
        })
package dev.vlfors.chainnews.query;

import org.springframework.modulith.ApplicationModule;
