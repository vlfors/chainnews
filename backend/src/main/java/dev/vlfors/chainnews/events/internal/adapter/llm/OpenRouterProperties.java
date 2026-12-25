package dev.vlfors.chainnews.events.internal.adapter.llm;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;

/**
 * OpenRouter transport settings. The API key is deliberately separated from
 * provider-neutral extraction properties and is never rendered by
 * {@link #toString()}.
 */
@ConfigurationProperties("chainnews.openrouter")
public record OpenRouterProperties(String baseUrl, String apiKey) {

    static final String DEFAULT_BASE_URL = "https://openrouter.ai/api/v1";

    public OpenRouterProperties {
        baseUrl = baseUrl == null ? DEFAULT_BASE_URL : baseUrl.strip();
        apiKey = apiKey == null ? "" : apiKey.strip();

        if (baseUrl.isEmpty()) {
            throw new IllegalArgumentException("baseUrl must not be blank");
        }
        var endpoint = requireHttpsEndpoint(baseUrl);
        baseUrl = stripTrailingSlash(endpoint.toString());
        if (apiKey.isEmpty()) {
            throw new IllegalArgumentException("apiKey must not be blank");
        }
    }

    @Override
    public String toString() {
        return "OpenRouterProperties[baseUrl=" + baseUrl + ", apiKey=<redacted>]";
    }

    private static URI requireHttpsEndpoint(String value) {
        URI endpoint;
        try {
            endpoint = URI.create(value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("baseUrl must be a valid URI", exception);
        }
        if (!"https".equalsIgnoreCase(endpoint.getScheme())
                || endpoint.getHost() == null
                || endpoint.getUserInfo() != null
                || endpoint.getQuery() != null
                || endpoint.getFragment() != null) {
            throw new IllegalArgumentException(
                    "baseUrl must be an HTTPS endpoint without credentials, " + "query, or fragment");
        }
        return endpoint;
    }

    private static String stripTrailingSlash(String value) {
        var result = value;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
