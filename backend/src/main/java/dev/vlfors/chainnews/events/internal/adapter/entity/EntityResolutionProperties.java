package dev.vlfors.chainnews.events.internal.adapter.entity;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("chainnews.events.entity-resolution")
public record EntityResolutionProperties(
        String algorithmVersion, Double fuzzyThreshold, Integer candidateLimit, Integer catalogScanLimit) {

    private static final String DEFAULT_VERSION = "entity-resolution-v8";

    public EntityResolutionProperties {
        algorithmVersion = algorithmVersion == null ? DEFAULT_VERSION : algorithmVersion.strip();
        fuzzyThreshold = fuzzyThreshold == null ? 0.72 : fuzzyThreshold;
        candidateLimit = candidateLimit == null ? 10 : candidateLimit;
        catalogScanLimit = catalogScanLimit == null ? 5_000 : catalogScanLimit;
        if (algorithmVersion.isEmpty()) {
            throw new IllegalArgumentException("Entity resolution algorithm-version must not be blank");
        }
        if (!Double.isFinite(fuzzyThreshold) || fuzzyThreshold <= 0.0 || fuzzyThreshold >= 1.0) {
            throw new IllegalArgumentException("Entity resolution fuzzy-threshold must be between 0 and 1");
        }
        if (candidateLimit < 1 || candidateLimit > 100) {
            throw new IllegalArgumentException("Entity resolution candidate-limit must be between 1 and 100");
        }
        if (catalogScanLimit < candidateLimit || catalogScanLimit > 100_000) {
            throw new IllegalArgumentException(
                    "Entity resolution catalog-scan-limit must be between candidate-limit and 100000");
        }
    }
}
