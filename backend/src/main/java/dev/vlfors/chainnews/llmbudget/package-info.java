/**
 * Run-wide admission and audit for paid model calls. PostgreSQL is the source
 * of truth; provider billing is reconciliation only.
 */
@ApplicationModule(
        displayName = "Paid LLM Budget",
        allowedDependencies = {})
package dev.vlfors.chainnews.llmbudget;

import org.springframework.modulith.ApplicationModule;
