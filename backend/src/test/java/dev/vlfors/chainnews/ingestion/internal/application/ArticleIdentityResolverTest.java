package dev.vlfors.chainnews.ingestion.internal.application;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ArticleIdentityResolverTest {

    private static final UUID ARTICLE_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private final ArticleIdentityResolver resolver = new ArticleIdentityResolver();

    @Test
    void selectsVerifiedCanonicalBeforeProviderAndFinalUrl() {
        var resolution = resolver.resolve(List.of(
                match(ArticleIdentityResolver.Kind.FINAL_URL, "final", ARTICLE_ID),
                match(ArticleIdentityResolver.Kind.PROVIDER_EXTERNAL_ID, "provider", ARTICLE_ID),
                match(ArticleIdentityResolver.Kind.VERIFIED_CANONICAL, "canonical", ARTICLE_ID)));

        assertThat(resolution).hasValueSatisfying(result -> {
            assertThat(result.articleId()).isEqualTo(ARTICLE_ID);
            assertThat(result.matchedBy()).isEqualTo(ArticleIdentityResolver.Kind.VERIFIED_CANONICAL);
        });
    }

    @Test
    void usesProviderIdentityWhenVerifiedCanonicalDidNotMatch() {
        var resolution = resolver.resolve(List.of(
                match(ArticleIdentityResolver.Kind.PROVIDER_URL, "provider-url", ARTICLE_ID),
                match(ArticleIdentityResolver.Kind.FINAL_URL, "final", ARTICLE_ID),
                match(ArticleIdentityResolver.Kind.PROVIDER_EXTERNAL_ID, "provider", ARTICLE_ID)));

        assertThat(resolution)
                .hasValueSatisfying(result ->
                        assertThat(result.matchedBy()).isEqualTo(ArticleIdentityResolver.Kind.PROVIDER_EXTERNAL_ID));
    }

    @Test
    void rejectsConflictingIdentityEvidenceInsteadOfMergingArticles() {
        var otherArticleId = UUID.fromString("22222222-2222-2222-2222-222222222222");

        assertThatThrownBy(() -> resolver.resolve(List.of(
                        match(ArticleIdentityResolver.Kind.VERIFIED_CANONICAL, "canonical", ARTICLE_ID),
                        match(ArticleIdentityResolver.Kind.PROVIDER_EXTERNAL_ID, "provider", otherArticleId))))
                .isInstanceOf(ArticleIdentityConflictException.class)
                .hasMessageContaining("VERIFIED_CANONICAL")
                .hasMessageContaining("PROVIDER_EXTERNAL_ID");
    }

    @Test
    void returnsEmptyWhenNoIdentityExistsYet() {
        assertThat(resolver.resolve(List.of())).isEmpty();
    }

    private ArticleIdentityResolver.Match match(ArticleIdentityResolver.Kind kind, String value, UUID articleId) {
        return new ArticleIdentityResolver.Match(kind, value, articleId);
    }
}
