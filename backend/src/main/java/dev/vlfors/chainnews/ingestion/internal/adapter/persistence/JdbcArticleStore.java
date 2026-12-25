package dev.vlfors.chainnews.ingestion.internal.adapter.persistence;

import dev.vlfors.chainnews.ingestion.internal.application.ArticleIdentityConflictException;
import dev.vlfors.chainnews.ingestion.internal.application.ArticleIdentityResolver;
import dev.vlfors.chainnews.ingestion.internal.application.port.FetchedArticle;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleStore;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleSaveOutcome;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleSaveResult;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleUrlIdentityKind;
import dev.vlfors.chainnews.ingestion.internal.application.port.SourcePayload;
import dev.vlfors.chainnews.ingestion.internal.domain.ArticleIdentityPolicy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.sql.Types;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

/**
 * PostgreSQL adapter that resolves article identities and atomically stores the
 * canonical article, delivery audit, URL aliases, provider IDs, and raw payloads.
 */
@Repository
public class JdbcArticleStore implements ArticleStore {

    private final JdbcClient jdbcClient;
    private final ArticleIdentityPolicy identityPolicy;
    private final ArticleIdentityResolver identityResolver;

    public JdbcArticleStore(
            JdbcClient jdbcClient, ArticleIdentityPolicy identityPolicy, ArticleIdentityResolver identityResolver) {
        this.jdbcClient = jdbcClient;
        this.identityPolicy = identityPolicy;
        this.identityResolver = identityResolver;
    }

    @Override
    @Transactional
    public ArticleSaveResult save(UUID sourceId, UUID ingestionRunId, FetchedArticle fetchedArticle) {
        var article = fetchedArticle.article();
        var urlIdentities = collectUrlIdentities(fetchedArticle);
        var primaryUrl = primaryUrl(urlIdentities);
        var articleKey = identityPolicy.urlHash(primaryUrl);
        var identityResolution =
                identityResolver.resolve(findIdentityMatches(sourceId, article.providerExternalId(), urlIdentities));

        var newArticleId = UUID.randomUUID();
        var insertedArticleId = identityResolution.isPresent()
                ? Optional.<UUID>empty()
                : jdbcClient
                        .sql("""
                        INSERT INTO articles (
                            id,
                            article_key,
                            publisher,
                            canonical_url,
                            title,
                            content,
                            content_fingerprint,
                            language,
                            published_at,
                            first_received_at,
                            processing_state
                        )
                        VALUES (
                            :id,
                            :articleKey,
                            :publisher,
                            :canonicalUrl,
                            :title,
                            :content,
                            :contentFingerprint,
                            :language,
                            :publishedAt,
                            CURRENT_TIMESTAMP,
                            'NEW'
                        )
                        ON CONFLICT (article_key) DO NOTHING
                        RETURNING id
                        """)
                        .param("id", newArticleId)
                        .param("articleKey", articleKey)
                        .param("publisher", article.publisher())
                        .param("canonicalUrl", primaryUrl.toASCIIString())
                        .param("title", article.title())
                        .param("content", article.content())
                        .param("contentFingerprint", identityPolicy.contentFingerprint(article.content()))
                        .param("language", article.language())
                        .param("publishedAt", article.publishedAt().atOffset(ZoneOffset.UTC))
                        .query(UUID.class)
                        .optional();

        UUID articleId;
        ArticleSaveOutcome outcome;
        if (identityResolution.isPresent()) {
            articleId = identityResolution.orElseThrow().articleId();
            outcome = ArticleSaveOutcome.DUPLICATE;
        } else if (insertedArticleId.isPresent()) {
            articleId = insertedArticleId.get();
            outcome = ArticleSaveOutcome.STORED;
        } else {
            articleId = findArticleId(articleKey);
            outcome = ArticleSaveOutcome.DUPLICATE;
        }

        registerProviderIdentity(sourceId, article.providerExternalId(), articleId);
        registerUrlIdentities(urlIdentities, articleId);

        var deliveryId = UUID.randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO article_deliveries (
                            id,
                            ingestion_run_id,
                            article_id,
                            provider_external_id,
                            original_url,
                            outcome,
                            received_at
                        )
                        VALUES (
                            :id,
                            :ingestionRunId,
                            :articleId,
                            :providerExternalId,
                            :originalUrl,
                            :outcome,
                            CURRENT_TIMESTAMP
                        )
                        """)
                .param("id", deliveryId)
                .param("ingestionRunId", ingestionRunId)
                .param("articleId", articleId)
                .param("providerExternalId", article.providerExternalId(), Types.VARCHAR)
                .param("originalUrl", article.originalUrl().toASCIIString())
                .param("outcome", outcome.name())
                .update();

        for (var payload : fetchedArticle.payloads()) {
            savePayload(deliveryId, payload);
        }

        return new ArticleSaveResult(articleId, outcome);
    }

    private Map<String, UrlIdentity> collectUrlIdentities(FetchedArticle fetchedArticle) {
        var identities = new LinkedHashMap<String, UrlIdentity>();
        for (var identity : fetchedArticle.urlIdentities()) {
            addUrlIdentity(identities, identity.url(), identity.kind());
        }
        return identities;
    }

    private void addUrlIdentity(Map<String, UrlIdentity> identities, URI url, ArticleUrlIdentityKind kind) {
        var normalizedUrl = identityPolicy.normalizeUrl(url);
        var hash = identityPolicy.urlHash(normalizedUrl);
        identities.merge(
                hash, new UrlIdentity(normalizedUrl, kind), (existing, candidate) -> stronger(existing, candidate));
    }

    private UrlIdentity stronger(UrlIdentity first, UrlIdentity second) {
        return urlPriority(first.kind()) <= urlPriority(second.kind()) ? first : second;
    }

    private URI primaryUrl(Map<String, UrlIdentity> identities) {
        return identities.values().stream()
                .min(Comparator.comparingInt(identity -> urlPriority(identity.kind())))
                .map(UrlIdentity::url)
                .orElseThrow(() -> new IllegalArgumentException("At least one article URL identity is required"));
    }

    private List<ArticleIdentityResolver.Match> findIdentityMatches(
            UUID sourceId, String providerExternalId, Map<String, UrlIdentity> urlIdentities) {
        var matches = new ArrayList<ArticleIdentityResolver.Match>();
        findUrlMatches(
                urlIdentities,
                ArticleUrlIdentityKind.VERIFIED_CANONICAL,
                ArticleIdentityResolver.Kind.VERIFIED_CANONICAL,
                matches);
        if (providerExternalId != null) {
            jdbcClient
                    .sql("""
                            SELECT article_id
                            FROM article_provider_identities
                            WHERE source_id = :sourceId
                              AND provider_external_id = :providerExternalId
                            """)
                    .param("sourceId", sourceId)
                    .param("providerExternalId", providerExternalId)
                    .query(UUID.class)
                    .optional()
                    .ifPresent(articleId -> matches.add(new ArticleIdentityResolver.Match(
                            ArticleIdentityResolver.Kind.PROVIDER_EXTERNAL_ID,
                            sourceId + ":" + providerExternalId,
                            articleId)));
        }
        findUrlMatches(
                urlIdentities, ArticleUrlIdentityKind.FINAL_URL, ArticleIdentityResolver.Kind.FINAL_URL, matches);
        findUrlMatches(
                urlIdentities, ArticleUrlIdentityKind.PROVIDER_URL, ArticleIdentityResolver.Kind.PROVIDER_URL, matches);
        return matches;
    }

    private void findUrlMatches(
            Map<String, UrlIdentity> urlIdentities,
            ArticleUrlIdentityKind urlKind,
            ArticleIdentityResolver.Kind resolverKind,
            List<ArticleIdentityResolver.Match> matches) {
        for (var entry : urlIdentities.entrySet()) {
            if (entry.getValue().kind() != urlKind) {
                continue;
            }
            jdbcClient
                    .sql("""
                            SELECT article_id
                            FROM article_url_identities
                            WHERE normalized_url_hash = :urlHash
                            """)
                    .param("urlHash", entry.getKey())
                    .query(UUID.class)
                    .optional()
                    .ifPresent(articleId -> matches.add(new ArticleIdentityResolver.Match(
                            resolverKind, entry.getValue().url().toASCIIString(), articleId)));
        }
    }

    private void registerProviderIdentity(UUID sourceId, String providerExternalId, UUID articleId) {
        if (providerExternalId == null) {
            return;
        }
        jdbcClient
                .sql("""
                        INSERT INTO article_provider_identities (
                            source_id,
                            provider_external_id,
                            article_id,
                            first_seen_at
                        )
                        VALUES (
                            :sourceId,
                            :providerExternalId,
                            :articleId,
                            CURRENT_TIMESTAMP
                        )
                        ON CONFLICT (source_id, provider_external_id) DO NOTHING
                        """)
                .param("sourceId", sourceId)
                .param("providerExternalId", providerExternalId)
                .param("articleId", articleId)
                .update();

        var registeredArticleId = jdbcClient
                .sql("""
                        SELECT article_id
                        FROM article_provider_identities
                        WHERE source_id = :sourceId
                          AND provider_external_id = :providerExternalId
                        """)
                .param("sourceId", sourceId)
                .param("providerExternalId", providerExternalId)
                .query(UUID.class)
                .single();
        requireSameArticle(articleId, registeredArticleId, "provider identity " + providerExternalId);
    }

    private void registerUrlIdentities(Map<String, UrlIdentity> identities, UUID articleId) {
        for (var entry : identities.entrySet()) {
            var hash = entry.getKey();
            var identity = entry.getValue();
            jdbcClient
                    .sql("""
                            INSERT INTO article_url_identities (
                                normalized_url_hash,
                                normalized_url,
                                article_id,
                                identity_kind,
                                first_seen_at
                            )
                            VALUES (
                                :urlHash,
                                :normalizedUrl,
                                :articleId,
                                :identityKind,
                                CURRENT_TIMESTAMP
                            )
                            ON CONFLICT (normalized_url_hash) DO NOTHING
                            """)
                    .param("urlHash", hash)
                    .param("normalizedUrl", identity.url().toASCIIString())
                    .param("articleId", articleId)
                    .param("identityKind", identity.kind().name())
                    .update();

            var registered = jdbcClient
                    .sql("""
                            SELECT article_id, normalized_url, identity_kind
                            FROM article_url_identities
                            WHERE normalized_url_hash = :urlHash
                            """)
                    .param("urlHash", hash)
                    .query((resultSet, rowNumber) -> new RegisteredUrlIdentity(
                            resultSet.getObject("article_id", UUID.class),
                            resultSet.getString("normalized_url"),
                            ArticleUrlIdentityKind.valueOf(resultSet.getString("identity_kind"))))
                    .single();
            if (!registered.normalizedUrl().equals(identity.url().toASCIIString())) {
                throw new ArticleIdentityConflictException("URL identity hash collision for " + identity.url());
            }
            requireSameArticle(articleId, registered.articleId(), "URL identity " + identity.url());
            upgradeIdentityKind(hash, identity.kind(), registered.identityKind());
        }
    }

    private void upgradeIdentityKind(String hash, ArticleUrlIdentityKind candidate, ArticleUrlIdentityKind registered) {
        if (urlPriority(candidate) >= urlPriority(registered)) {
            return;
        }
        jdbcClient
                .sql("""
                        UPDATE article_url_identities
                        SET identity_kind = :identityKind
                        WHERE normalized_url_hash = :urlHash
                        """)
                .param("identityKind", candidate.name())
                .param("urlHash", hash)
                .update();
    }

    private int urlPriority(ArticleUrlIdentityKind kind) {
        return switch (kind) {
            case VERIFIED_CANONICAL -> 0;
            case FINAL_URL -> 1;
            case PROVIDER_URL -> 2;
        };
    }

    private void requireSameArticle(UUID expected, UUID actual, String identity) {
        if (!expected.equals(actual)) {
            throw new ArticleIdentityConflictException(
                    identity + " is already assigned to article " + actual + " instead of " + expected);
        }
    }

    private void savePayload(UUID deliveryId, SourcePayload payload) {
        var body = payload.body();
        var compressed = gzip(body);
        jdbcClient
                .sql("""
                        INSERT INTO article_source_payloads (
                            id,
                            article_delivery_id,
                            payload_kind,
                            original_url,
                            final_url,
                            media_type,
                            compression,
                            payload,
                            uncompressed_size,
                            payload_fingerprint,
                            fetched_at,
                            stored_at
                        )
                        VALUES (
                            :id,
                            :articleDeliveryId,
                            :payloadKind,
                            :originalUrl,
                            :finalUrl,
                            :mediaType,
                            'GZIP',
                            :payload,
                            :uncompressedSize,
                            :payloadFingerprint,
                            :fetchedAt,
                            CURRENT_TIMESTAMP
                        )
                        """)
                .param("id", UUID.randomUUID())
                .param("articleDeliveryId", deliveryId)
                .param("payloadKind", payload.kind().name())
                .param("originalUrl", payload.originalUrl().toASCIIString())
                .param("finalUrl", payload.finalUrl().toASCIIString())
                .param("mediaType", payload.mediaType())
                .param("payload", compressed)
                .param("uncompressedSize", body.length)
                .param("payloadFingerprint", identityPolicy.payloadFingerprint(body))
                .param("fetchedAt", payload.fetchedAt().atOffset(ZoneOffset.UTC))
                .update();
    }

    private byte[] gzip(byte[] value) {
        try {
            var output = new ByteArrayOutputStream();
            try (var gzip = new GZIPOutputStream(output)) {
                gzip.write(value);
            }
            return output.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("Could not compress source payload", exception);
        }
    }

    private UUID findArticleId(String articleKey) {
        return jdbcClient
                .sql("""
                        SELECT id
                        FROM articles
                        WHERE article_key = :articleKey
                        """)
                .param("articleKey", articleKey)
                .query(UUID.class)
                .single();
    }

    private record UrlIdentity(URI url, ArticleUrlIdentityKind kind) {}

    private record RegisteredUrlIdentity(UUID articleId, String normalizedUrl, ArticleUrlIdentityKind identityKind) {}
}
