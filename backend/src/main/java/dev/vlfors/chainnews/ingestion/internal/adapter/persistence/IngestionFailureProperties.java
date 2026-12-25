package dev.vlfors.chainnews.ingestion.internal.adapter.persistence;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("chainnews.ingestion.failure-retry")
record IngestionFailureProperties(Integer maxAttempts) {

    private static final int DEFAULT_MAX_ATTEMPTS = 3;

    IngestionFailureProperties {
        maxAttempts = maxAttempts == null ? DEFAULT_MAX_ATTEMPTS : maxAttempts;
        if (maxAttempts < 1 || maxAttempts > 20) {
            throw new IllegalArgumentException("Ingestion failure max-attempts must be between 1 and 20");
        }
    }
}
