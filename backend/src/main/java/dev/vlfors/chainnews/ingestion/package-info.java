/**
 * Accepts and normalizes incoming news articles.
 *
 * <p>The module is intentionally dependency-free until its first public
 * application contract is introduced.</p>
 */
@ApplicationModule(
        displayName = "Article Ingestion",
        allowedDependencies = {})
package dev.vlfors.chainnews.ingestion;

import org.springframework.modulith.ApplicationModule;
