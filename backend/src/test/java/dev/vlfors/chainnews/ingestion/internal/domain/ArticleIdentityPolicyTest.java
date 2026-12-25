package dev.vlfors.chainnews.ingestion.internal.domain;

import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;

class ArticleIdentityPolicyTest {

    private final ArticleIdentityPolicy policy = new ArticleIdentityPolicy();

    @Test
    void removesFragmentDefaultPortAndTrailingSlash() {
        assertThat(policy.normalizeUrl(URI.create("HTTPS://Example.COM:443/news/story/#section")))
                .isEqualTo(URI.create("https://example.com/news/story"));
    }

    @Test
    void cleanAndTrackingUrlsHaveTheSameIdentity() {
        var clean = URI.create("https://publisher.test/news/story?id=42");
        var tracked = URI.create("https://publisher.test/news/story?utm_source=rss&id=42&gclid=x&fbclid=y");

        assertThat(policy.urlHash(tracked)).isEqualTo(policy.urlHash(clean));
    }

    @Test
    void sortsRemainingQueryParameters() {
        assertThat(policy.normalizeUrl(URI.create("https://publisher.test/news?z=2&a=1&z=1")))
                .isEqualTo(URI.create("https://publisher.test/news?a=1&z=1&z=2"));
    }

    @Test
    void doesNotDecodeEscapedPathSeparators() {
        assertThat(policy.normalizeUrl(URI.create("https://publisher.test/archive/a%2Fb/")))
                .isEqualTo(URI.create("https://publisher.test/archive/a%2Fb"));
    }

    @Test
    void normalizesUnicodeAndWhitespaceForContentFingerprintOnly() {
        assertThat(policy.contentFingerprint("  Cafe\u0301\n\tarticle  "))
                .isEqualTo(policy.contentFingerprint("Caf\u00e9 article"));
    }
}
