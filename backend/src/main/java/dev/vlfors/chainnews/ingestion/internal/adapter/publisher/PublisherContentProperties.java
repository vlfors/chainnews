package dev.vlfors.chainnews.ingestion.internal.adapter.publisher;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Map;

@ConfigurationProperties("chainnews.ingestion.publisher-content")
record PublisherContentProperties(Boolean enabled, Map<String, Boolean> sources) {

    private static final boolean DEFAULT_ENABLED = true;

    PublisherContentProperties {
        enabled = enabled == null ? DEFAULT_ENABLED : enabled;
        sources = sources == null ? Map.of() : Map.copyOf(sources);
    }

    boolean enabledFor(String sourceCode) {
        return sources.getOrDefault(sourceCode, enabled);
    }
}
