/**
 * Public, versioned read contract of immutable causal analysis results: the exact detail behind
 * a {@code causal-assessment.completed.v2} notification, including the Event facts and the
 * historical evidence catalog the result was produced from. It also owns the additive open-endpoint,
 * proposition and material-reuse contracts used by the v3 migration. Results stay untrusted.
 */
@NamedInterface("analysis-results")
package dev.vlfors.chainnews.causality.analysisresults;

import org.springframework.modulith.NamedInterface;
