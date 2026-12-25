package dev.vlfors.chainnews.causality.internal.adapter.llm;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** Provider-specific routes used only for the independent Terra review. */
@ConfigurationProperties("chainnews.causality.terra-routing")
record TerraModelRoutingProperties(
        boolean enabled,
        Duration timeout,
        String groqBaseUrl,
        String groqApiKey,
        String groqModel,
        String cloudflareBaseUrl,
        String cloudflareAccountId,
        String cloudflareApiToken,
        String cloudflareModel,
        String openrouterModel) {
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(60);

    TerraModelRoutingProperties {
        timeout = timeout == null ? DEFAULT_TIMEOUT : timeout;
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("terra routing timeout must be positive");
        }
        groqBaseUrl = value(groqBaseUrl, "https://api.groq.com/openai/v1");
        groqApiKey = value(groqApiKey, "");
        groqModel = value(groqModel, "");
        cloudflareBaseUrl = value(cloudflareBaseUrl, "https://api.cloudflare.com/client/v4/accounts");
        cloudflareAccountId = value(cloudflareAccountId, "");
        cloudflareApiToken = value(cloudflareApiToken, "");
        cloudflareModel = value(cloudflareModel, "");
        openrouterModel = value(openrouterModel, "");
    }

    boolean groqConfigured() {
        return !groqApiKey.isEmpty();
    }

    String requiredGroqModel() {
        return requireModel(groqModel, "CHAINNEWS_TERRA_GROQ_MODEL");
    }

    boolean cloudflareConfigured() {
        return !cloudflareAccountId.isEmpty() && !cloudflareApiToken.isEmpty();
    }

    boolean cloudflarePartiallyConfigured() {
        return cloudflareAccountId.isEmpty() != cloudflareApiToken.isEmpty();
    }

    String requiredCloudflareModel() {
        return requireModel(cloudflareModel, "CHAINNEWS_TERRA_CF_MODEL");
    }

    String requiredOpenrouterModel() {
        return requireModel(openrouterModel, "CHAINNEWS_TERRA_OPENROUTER_MODEL");
    }

    String cloudflareApiBaseUrl() {
        return stripTrailingSlash(cloudflareBaseUrl) + "/" + cloudflareAccountId + "/ai/v1";
    }

    private static String value(String candidate, String fallback) {
        return candidate == null || candidate.isBlank() ? fallback : candidate.strip();
    }

    private static String requireModel(String model, String variable) {
        if (model.isEmpty()) throw new IllegalStateException(variable + " must configure the Terra provider model");
        return model;
    }

    private static String stripTrailingSlash(String value) {
        var result = value;
        while (result.endsWith("/")) result = result.substring(0, result.length() - 1);
        return result;
    }
}
