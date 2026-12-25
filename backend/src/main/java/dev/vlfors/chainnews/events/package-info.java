/**
 * Extracts source-bound event mentions from articles and separately resolves
 * validated mentions into canonical events.
 *
 * <p>Extraction describes what an article claims. It does not verify that an
 * event happened, merge mentions, infer causality, or create graph
 * projections.</p>
 */
@ApplicationModule(
        displayName = "Event Extraction and Resolution",
        allowedDependencies = {"llmbudget :: admission"})
package dev.vlfors.chainnews.events;

import org.springframework.modulith.ApplicationModule;
