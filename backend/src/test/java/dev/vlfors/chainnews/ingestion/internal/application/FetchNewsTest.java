package dev.vlfors.chainnews.ingestion.internal.application;

import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleSaveOutcome;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleSaveResult;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleStore;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleContentEnricher;
import dev.vlfors.chainnews.ingestion.internal.application.port.FetchedArticle;
import dev.vlfors.chainnews.ingestion.internal.application.port.IngestionCheckpointStore;
import dev.vlfors.chainnews.ingestion.internal.application.port.IngestionTelemetry;
import dev.vlfors.chainnews.ingestion.internal.application.port.IngestionFailureDecision;
import dev.vlfors.chainnews.ingestion.internal.application.port.IngestionFailureStore;
import dev.vlfors.chainnews.ingestion.internal.application.port.IngestionRunStore;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchBatch;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchFailure;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchFailureType;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSource;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceCatalog;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceRepository;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceDefinition;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceType;
import dev.vlfors.chainnews.ingestion.internal.domain.ArticleIdentityPolicy;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsArticle;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsFetchRequest;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.TransientDataAccessResourceException;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FetchNewsTest {

    private static final NewsQuery QUERY = NewsQuery.us("energy markets");
    private static final UUID SOURCE_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final Instant RUN_TIME = Instant.parse("2026-10-08T12:00:00Z");

    @Test
    void repeatedDeliveryIsReportedAsDuplicate() {
        var article = article("same-id", "same-story");
        var articleStore = new InMemoryArticleStore();
        var runStore = new InMemoryRunStore();
        var fetchNews = useCase(sourceWith(article), articleStore, runStore);

        var firstRun = fetchNews.execute("google-news", QUERY);
        var secondRun = fetchNews.execute("google-news", QUERY);

        assertThat(firstRun).isEqualTo(new FetchNewsResult(1, 1, 0, 0));
        assertThat(secondRun).isEqualTo(new FetchNewsResult(1, 0, 1, 0));
        assertThat(articleStore.articleKeys).hasSize(1);
        assertThat(articleStore.deliveries).hasSize(2);
    }

    @Test
    void runActiveInAnotherInstanceIsReportedWithTheSourceCodeAndFetchesNothing() {
        var articleStore = new InMemoryArticleStore();
        var runStore = new InMemoryRunStore();
        runStore.runningElsewhere = true;
        var fetchNews = useCase(sourceWith(article("id", "story")), articleStore, runStore);

        assertThatThrownBy(() -> fetchNews.execute("google-news", NewsQuery.us("bitcoin")))
                .isInstanceOf(IngestionAlreadyRunningException.class)
                .hasMessageEndingWith("google-news");
        assertThat(articleStore.articleKeys).isEmpty();
        assertThat(runStore.runFailures).isEmpty();
    }

    @Test
    void sameArticleFromDifferentQueriesIsReportedAsDuplicate() {
        var article = article("same-id", "same-story");
        var articleStore = new InMemoryArticleStore();
        var fetchNews = useCase(sourceWith(article), articleStore, new InMemoryRunStore());

        var firstTopic = fetchNews.execute("google-news", NewsQuery.us("bitcoin"));
        var secondTopic = fetchNews.execute("google-news", NewsQuery.us("blockchain"));

        assertThat(firstTopic).isEqualTo(new FetchNewsResult(1, 1, 0, 0));
        assertThat(secondTopic).isEqualTo(new FetchNewsResult(1, 0, 1, 0));
        assertThat(articleStore.articleKeys).hasSize(1);
        assertThat(articleStore.deliveries).hasSize(2);
    }

    @Test
    void sameProviderIdForDifferentCanonicalUrlsIsADuplicate() {
        var source =
                sourceWith(article("shared-provider-id", "reuters-story"), article("shared-provider-id", "ap-story"));
        var articleStore = new InMemoryArticleStore();

        var result = useCase(source, articleStore, new InMemoryRunStore()).execute("google-news", QUERY);

        assertThat(result).isEqualTo(new FetchNewsResult(2, 1, 1, 0));
        assertThat(articleStore.articleKeys).hasSize(1);
    }

    @Test
    void sameContentAtDifferentPublisherUrlsCreatesTwoArticles() {
        var source = sourceWith(
                article("reuters-id", "reuters-story", "Reuters", "reuters.test"),
                article("ap-id", "ap-story", "AP", "ap.test"));
        var articleStore = new InMemoryArticleStore();

        var result = useCase(source, articleStore, new InMemoryRunStore()).execute("google-news", QUERY);

        assertThat(result).isEqualTo(new FetchNewsResult(2, 2, 0, 0));
        assertThat(articleStore.articleKeys).hasSize(2);
    }

    @Test
    void oneBrokenFeedEntryDoesNotDiscardValidArticles() {
        var source = new StubNewsSource(
                List.of(FetchedArticle.withoutPayload(article("valid-id", "valid-story"))),
                List.of(new NewsFetchFailure("https://example.test/broken", "HTTP_403")));
        var runStore = new InMemoryRunStore();
        var checkpointStore = new InMemoryCheckpointStore(null);

        var result = useCase(source, new InMemoryArticleStore(), runStore, checkpointStore)
                .execute("google-news", QUERY);

        assertThat(result).isEqualTo(new FetchNewsResult(2, 1, 0, 1));
        assertThat(runStore.failures)
                .singleElement()
                .satisfies(failure -> assertThat(failure.location()).isEqualTo("https://example.test/broken"));
        assertThat(checkpointStore.checkpoint).isEqualTo(RUN_TIME);
    }

    @Test
    void countsFetchFailuresByTypeAndCheckpointSaveFailuresBySource() {
        var failure = NewsFetchFailure.retryable(
                "https://news.google.test/articles/x",
                NewsFetchFailureType.URL_RESOLUTION_FAILED,
                "URL_RESOLUTION_FAILED: decoder",
                RUN_TIME.minusSeconds(60));
        var telemetry = new RecordingTelemetry();
        var fetchNews = useCase(
                new StubNewsSource(List.of(), List.of(failure)),
                new InMemoryArticleStore(),
                new InMemoryRunStore(),
                new FailingCheckpointStore(),
                new InMemoryFailureStore(3),
                (sourceCode, fetchedArticle) -> fetchedArticle,
                telemetry);

        fetchNews.execute("google-news", QUERY);

        assertThat(telemetry.events).containsExactly("google-news:URL_RESOLUTION_FAILED", "google-news:CHECKPOINT");
    }

    @Test
    void retryableFailureStopsCheckpointOnlyUntilAttemptLimit() {
        var failedAt = RUN_TIME.minusSeconds(1800);
        var failure = NewsFetchFailure.retryable(
                "https://news.google.test/articles/temporary",
                NewsFetchFailureType.PUBLISHER_UNAVAILABLE,
                "Publisher returned HTTP 503",
                failedAt);
        var source = new StubNewsSource(List.of(), List.of(failure));
        var checkpointStore = new InMemoryCheckpointStore(null);
        var failureStore = new InMemoryFailureStore(3);
        var fetchNews =
                useCase(source, new InMemoryArticleStore(), new InMemoryRunStore(), checkpointStore, failureStore);

        fetchNews.execute("google-news", QUERY);
        assertThat(checkpointStore.checkpoint).isEqualTo(failedAt);

        fetchNews.execute("google-news", QUERY);
        assertThat(checkpointStore.checkpoint).isEqualTo(failedAt);

        fetchNews.execute("google-news", QUERY);
        assertThat(checkpointStore.checkpoint).isEqualTo(RUN_TIME);
        assertThat(failureStore.attempts).containsEntry(failure.location(), 3);
    }

    @Test
    void commonPublisherEnrichmentFailureIsTrackedForGNews() {
        var publishedAt = RUN_TIME.minusSeconds(1800);
        var providerArticle = new NewsArticle(
                "gnews-id",
                URI.create("https://publisher.test/news/gnews-story"),
                URI.create("https://publisher.test/news/gnews-story"),
                "GNews story",
                "Publisher",
                publishedAt,
                "Truncated GNews content.",
                "en");
        NewsSource gnews = new NewsSource() {
            @Override
            public NewsSourceType type() {
                return NewsSourceType.GNEWS_API;
            }

            @Override
            public NewsFetchBatch fetch(NewsFetchRequest request) {
                return new NewsFetchBatch(
                        List.of(FetchedArticle.withoutPayload(providerArticle)), List.of(), request.toInclusive());
            }
        };
        ArticleContentEnricher failingEnricher = (sourceCode, fetchedArticle) -> {
            throw new ArticleContentEnrichmentException(
                    NewsFetchFailureType.PUBLISHER_UNAVAILABLE, "Publisher returned HTTP 503");
        };
        var runStore = new InMemoryRunStore();
        var checkpointStore = new InMemoryCheckpointStore(null);

        var result = useCase(
                        gnews,
                        new InMemoryArticleStore(),
                        runStore,
                        checkpointStore,
                        new InMemoryFailureStore(3),
                        failingEnricher)
                .execute("gnews", QUERY);

        assertThat(result).isEqualTo(new FetchNewsResult(1, 0, 0, 1));
        assertThat(runStore.failures).singleElement().satisfies(failure -> {
            assertThat(failure.type()).isEqualTo(NewsFetchFailureType.PUBLISHER_UNAVAILABLE);
            assertThat(failure.location())
                    .isEqualTo(providerArticle.originalUrl().toString());
        });
        assertThat(checkpointStore.checkpoint).isEqualTo(publishedAt);
    }

    @Test
    void blockedPublisherStoresArticleWithProviderContentAndKeepsTheFailureForAudit() {
        var publishedAt = RUN_TIME.minusSeconds(1800);
        var article = providerArticle("blocked-id", publishedAt);
        var articleStore = new InMemoryArticleStore();
        var runStore = new InMemoryRunStore();
        var checkpointStore = new InMemoryCheckpointStore(null);
        var failureStore = new InMemoryFailureStore(3);

        var result = useCase(
                        sourceWith(article),
                        articleStore,
                        runStore,
                        checkpointStore,
                        failureStore,
                        failingEnricher(NewsFetchFailureType.PUBLISHER_REJECTED, "Publisher returned HTTP 403"))
                .execute("google-news", QUERY);

        assertThat(result).isEqualTo(new FetchNewsResult(1, 1, 0, 0));
        assertThat(articleStore.deliveries).hasSize(1);
        assertThat(runStore.failures)
                .singleElement()
                .satisfies(failure -> assertThat(failure.type()).isEqualTo(NewsFetchFailureType.PUBLISHER_REJECTED));
        assertThat(failureStore.resolved)
                .as("the missing text stays visible as a DEAD failure")
                .doesNotContain(article.originalUrl().toString());
        assertThat(checkpointStore.checkpoint).isEqualTo(RUN_TIME);
    }

    @Test
    void retryablePublisherFailureStoresArticleWithProviderContentOnceAttemptsRunOut() {
        var publishedAt = RUN_TIME.minusSeconds(1800);
        var article = providerArticle("throttled-id", publishedAt);
        var articleStore = new InMemoryArticleStore();
        var checkpointStore = new InMemoryCheckpointStore(null);
        var fetchNews = useCase(
                sourceWith(article),
                articleStore,
                new InMemoryRunStore(),
                checkpointStore,
                new InMemoryFailureStore(3),
                failingEnricher(NewsFetchFailureType.PUBLISHER_RATE_LIMITED, "Publisher returned HTTP 429"));

        assertThat(fetchNews.execute("google-news", QUERY)).isEqualTo(new FetchNewsResult(1, 0, 0, 1));
        assertThat(fetchNews.execute("google-news", QUERY)).isEqualTo(new FetchNewsResult(1, 0, 0, 1));
        assertThat(articleStore.deliveries)
                .as("text may still arrive on a later attempt")
                .isEmpty();
        assertThat(checkpointStore.checkpoint).isEqualTo(publishedAt);

        assertThat(fetchNews.execute("google-news", QUERY)).isEqualTo(new FetchNewsResult(1, 1, 0, 0));
        assertThat(articleStore.deliveries).hasSize(1);
        assertThat(checkpointStore.checkpoint).isEqualTo(RUN_TIME);
    }

    private static NewsArticle providerArticle(String id, Instant publishedAt) {
        return new NewsArticle(
                id,
                URI.create("https://news.google.test/articles/" + id),
                URI.create("https://publisher.test/news/" + id),
                "Provider title " + id,
                "Publisher",
                publishedAt,
                "Provider title " + id,
                "en");
    }

    private static ArticleContentEnricher failingEnricher(NewsFetchFailureType type, String message) {
        return (sourceCode, fetchedArticle) -> {
            throw new ArticleContentEnrichmentException(type, message);
        };
    }

    @Test
    void identityConflictIsPermanentAndDoesNotHoldCheckpoint() {
        var source = sourceWith(article("conflicting-id", "conflicting-story"));
        var runStore = new InMemoryRunStore();
        var checkpointStore = new InMemoryCheckpointStore(null);

        var result = useCase(
                        source,
                        failingArticleStore(
                                new ArticleIdentityConflictException("Canonical and provider identities disagree")),
                        runStore,
                        checkpointStore)
                .execute("google-news", QUERY);

        assertThat(result).isEqualTo(new FetchNewsResult(1, 0, 0, 1));
        assertThat(runStore.failures)
                .singleElement()
                .satisfies(failure -> assertThat(failure.type()).isEqualTo(NewsFetchFailureType.IDENTITY_CONFLICT));
        assertThat(checkpointStore.checkpoint).isEqualTo(RUN_TIME);
    }

    @Test
    void invalidArticleDataIsPermanentAndDoesNotHoldCheckpoint() {
        var source = sourceWith(article("invalid-id", "invalid-story"));
        var runStore = new InMemoryRunStore();
        var checkpointStore = new InMemoryCheckpointStore(null);

        var result = useCase(
                        source,
                        failingArticleStore(new DataIntegrityViolationException("language exceeds VARCHAR(16)")),
                        runStore,
                        checkpointStore)
                .execute("google-news", QUERY);

        assertThat(result).isEqualTo(new FetchNewsResult(1, 0, 0, 1));
        assertThat(runStore.failures)
                .singleElement()
                .satisfies(failure -> assertThat(failure.type()).isEqualTo(NewsFetchFailureType.INVALID_ARTICLE_DATA));
        assertThat(checkpointStore.checkpoint).isEqualTo(RUN_TIME);
    }

    @Test
    void transientPersistenceFailureStopsCheckpointOnlyUntilAttemptLimit() {
        var failedAt = RUN_TIME.minusSeconds(1800);
        var failingArticle = article("temporarily-unavailable-id", "temporarily-unavailable-story", failedAt);
        var source = sourceWith(failingArticle);
        var runStore = new InMemoryRunStore();
        var checkpointStore = new InMemoryCheckpointStore(null);
        var failureStore = new InMemoryFailureStore(3);
        var fetchNews = useCase(
                source,
                failingArticleStore(new TransientDataAccessResourceException("PostgreSQL is temporarily unavailable")),
                runStore,
                checkpointStore,
                failureStore);

        fetchNews.execute("google-news", QUERY);
        assertThat(checkpointStore.checkpoint).isEqualTo(failedAt);

        fetchNews.execute("google-news", QUERY);
        assertThat(checkpointStore.checkpoint).isEqualTo(failedAt);

        fetchNews.execute("google-news", QUERY);
        assertThat(checkpointStore.checkpoint).isEqualTo(RUN_TIME);
        assertThat(failureStore.attempts)
                .containsEntry(failingArticle.originalUrl().toString(), 3);
        assertThat(runStore.failures)
                .extracting(NewsFetchFailure::type)
                .containsOnly(NewsFetchFailureType.PERSISTENCE_UNAVAILABLE);
    }

    @Test
    void unexpectedRuntimeFailureFailsRunAndDoesNotAdvanceCheckpoint() {
        var source = sourceWith(article("unexpected-id", "unexpected-story"));
        var runStore = new InMemoryRunStore();
        var checkpointStore = new InMemoryCheckpointStore(null);
        var fetchNews = useCase(
                source,
                failingArticleStore(new IllegalStateException("Unexpected application bug")),
                runStore,
                checkpointStore);

        assertThatThrownBy(() -> fetchNews.execute("google-news", QUERY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Unexpected application bug");

        assertThat(checkpointStore.checkpoint).isNull();
        assertThat(runStore.failures).isEmpty();
        assertThat(runStore.runFailures).singleElement().isInstanceOf(IllegalStateException.class);
    }

    @Test
    void doesNotRunTheSameSourceConcurrently() throws Exception {
        var enteredFetch = new CountDownLatch(1);
        var releaseFetch = new CountDownLatch(1);
        NewsSource blockingSource = new NewsSource() {
            @Override
            public NewsSourceType type() {
                return NewsSourceType.GOOGLE_NEWS_RSS;
            }

            @Override
            public NewsFetchBatch fetch(NewsFetchRequest request) {
                enteredFetch.countDown();
                try {
                    if (!releaseFetch.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("Timed out waiting to release news source");
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("Interrupted while waiting", exception);
                }
                return new NewsFetchBatch(List.of(), List.of(), request.toInclusive());
            }
        };
        var fetchNews = useCase(blockingSource, new InMemoryArticleStore(), new InMemoryRunStore());
        var firstRun = CompletableFuture.supplyAsync(() -> fetchNews.execute("google-news", QUERY));

        try {
            assertThat(enteredFetch.await(2, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> fetchNews.execute("google-news", QUERY))
                    .isInstanceOf(IngestionAlreadyRunningException.class)
                    .hasMessageContaining("google-news");
        } finally {
            releaseFetch.countDown();
        }

        assertThat(firstRun.get(2, TimeUnit.SECONDS)).isEqualTo(new FetchNewsResult(0, 0, 0, 0));
    }

    @Test
    void usesCheckpointWithOverlapAndAdvancesItAfterSuccessfulRun() {
        var previousCheckpoint = RUN_TIME.minusSeconds(3600);
        var checkpointStore = new InMemoryCheckpointStore(previousCheckpoint);
        var source = new CapturingNewsSource();

        useCase(source, new InMemoryArticleStore(), new InMemoryRunStore(), checkpointStore)
                .execute("google-news", QUERY);

        assertThat(source.request.fromInclusive()).isEqualTo(previousCheckpoint.minusSeconds(600));
        assertThat(source.request.toInclusive()).isEqualTo(RUN_TIME);
        assertThat(checkpointStore.checkpoint).isEqualTo(RUN_TIME);
    }

    @Test
    void advancesCheckpointOnlyThroughTheIntervalCompletedByTheAdapter() {
        var completedThrough = RUN_TIME.minusSeconds(1800);
        var checkpointStore = new InMemoryCheckpointStore(null);
        NewsSource partiallyCompletedSource = new NewsSource() {
            @Override
            public NewsSourceType type() {
                return NewsSourceType.GOOGLE_NEWS_RSS;
            }

            @Override
            public NewsFetchBatch fetch(NewsFetchRequest request) {
                return new NewsFetchBatch(List.of(), List.of(), completedThrough);
            }
        };

        useCase(partiallyCompletedSource, new InMemoryArticleStore(), new InMemoryRunStore(), checkpointStore)
                .execute("google-news", QUERY);

        assertThat(checkpointStore.checkpoint).isEqualTo(completedThrough);
    }

    private static FetchNews useCase(NewsSource source, ArticleStore articleStore, IngestionRunStore runStore) {
        return useCase(source, articleStore, runStore, new InMemoryCheckpointStore(null), new InMemoryFailureStore(3));
    }

    private static FetchNews useCase(
            NewsSource source,
            ArticleStore articleStore,
            IngestionRunStore runStore,
            IngestionCheckpointStore checkpointStore) {
        return useCase(source, articleStore, runStore, checkpointStore, new InMemoryFailureStore(3));
    }

    private static FetchNews useCase(
            NewsSource source,
            ArticleStore articleStore,
            IngestionRunStore runStore,
            IngestionCheckpointStore checkpointStore,
            IngestionFailureStore failureStore) {
        return useCase(
                source,
                articleStore,
                runStore,
                checkpointStore,
                failureStore,
                (sourceCode, fetchedArticle) -> fetchedArticle);
    }

    private static FetchNews useCase(
            NewsSource source,
            ArticleStore articleStore,
            IngestionRunStore runStore,
            IngestionCheckpointStore checkpointStore,
            IngestionFailureStore failureStore,
            ArticleContentEnricher articleContentEnricher) {
        return useCase(
                source,
                articleStore,
                runStore,
                checkpointStore,
                failureStore,
                articleContentEnricher,
                new RecordingTelemetry());
    }

    private static FetchNews useCase(
            NewsSource source,
            ArticleStore articleStore,
            IngestionRunStore runStore,
            IngestionCheckpointStore checkpointStore,
            IngestionFailureStore failureStore,
            ArticleContentEnricher articleContentEnricher,
            IngestionTelemetry telemetry) {
        NewsSourceCatalog catalog = sourceCode -> new NewsSourceDefinition(sourceCode, "Test source", source.type());
        NewsSourceRepository sourceRepository = definition -> SOURCE_ID;
        var clock = Clock.fixed(RUN_TIME, ZoneOffset.UTC);
        return new FetchNews(
                catalog,
                new NewsSourceRegistry(List.of(source)),
                sourceRepository,
                articleContentEnricher,
                new IngestArticle(articleStore, event -> {}, () -> {}, clock),
                runStore,
                checkpointStore,
                failureStore,
                clock,
                telemetry);
    }

    private static NewsSource sourceWith(NewsArticle... articles) {
        return new StubNewsSource(
                Arrays.stream(articles).map(FetchedArticle::withoutPayload).toList(), List.of());
    }

    private static NewsArticle article(String providerExternalId, String slug) {
        return article(providerExternalId, slug, "Reuters", "publisher.test");
    }

    private static NewsArticle article(String providerExternalId, String slug, Instant publishedAt) {
        var base = article(providerExternalId, slug);
        return new NewsArticle(
                base.providerExternalId(),
                base.originalUrl(),
                base.canonicalUrl(),
                base.title(),
                base.publisher(),
                publishedAt,
                base.content(),
                base.language());
    }

    private static NewsArticle article(String providerExternalId, String slug, String publisher, String publisherHost) {
        var originalUrl = URI.create("https://news.google.test/articles/" + providerExternalId);
        return new NewsArticle(
                providerExternalId,
                originalUrl,
                URI.create("https://" + publisherHost + "/articles/" + slug),
                "Energy market update",
                publisher,
                Instant.parse("2026-10-02T12:00:00Z"),
                "A sufficiently useful article body.",
                "en");
    }

    private record StubNewsSource(List<FetchedArticle> articles, List<NewsFetchFailure> failures)
            implements NewsSource {

        @Override
        public NewsSourceType type() {
            return NewsSourceType.GOOGLE_NEWS_RSS;
        }

        @Override
        public NewsFetchBatch fetch(NewsFetchRequest request) {
            return new NewsFetchBatch(articles, failures, request.toInclusive());
        }
    }

    private static ArticleStore failingArticleStore(RuntimeException failure) {
        return (sourceId, ingestionRunId, fetchedArticle) -> {
            throw failure;
        };
    }

    private static final class CapturingNewsSource implements NewsSource {

        private NewsFetchRequest request;

        @Override
        public NewsSourceType type() {
            return NewsSourceType.GOOGLE_NEWS_RSS;
        }

        @Override
        public NewsFetchBatch fetch(NewsFetchRequest request) {
            this.request = request;
            return new NewsFetchBatch(List.of(), List.of(), request.toInclusive());
        }
    }

    private static final class RecordingTelemetry implements IngestionTelemetry {
        private final List<String> events = new ArrayList<>();

        @Override
        public void articleIngested() {}

        @Override
        public void fetchFailure(String sourceCode, String failureType) {
            events.add(sourceCode + ":" + failureType);
        }

        @Override
        public void checkpointSaveFailed(String sourceCode) {
            events.add(sourceCode + ":CHECKPOINT");
        }
    }

    private static final class FailingCheckpointStore implements IngestionCheckpointStore {
        @Override
        public Optional<Instant> find(UUID sourceId, NewsQuery query) {
            return Optional.empty();
        }

        @Override
        public void save(UUID sourceId, NewsQuery query, Instant checkpoint) {
            throw new IllegalStateException("database unavailable");
        }
    }

    private static final class InMemoryCheckpointStore implements IngestionCheckpointStore {

        private Instant checkpoint;

        private InMemoryCheckpointStore(Instant checkpoint) {
            this.checkpoint = checkpoint;
        }

        @Override
        public Optional<Instant> find(UUID sourceId, NewsQuery query) {
            return Optional.ofNullable(checkpoint);
        }

        @Override
        public void save(UUID sourceId, NewsQuery query, Instant checkpoint) {
            this.checkpoint = checkpoint;
        }
    }

    private static final class InMemoryFailureStore implements IngestionFailureStore {

        private final int maxAttempts;
        private final Map<String, Integer> attempts = new HashMap<>();
        private final Set<String> resolved = new HashSet<>();

        private InMemoryFailureStore(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        @Override
        public IngestionFailureDecision record(UUID ingestionRunId, UUID sourceId, NewsFetchFailure failure) {
            if (resolved.contains(failure.location()) || !failure.isRetryable()) {
                return IngestionFailureDecision.DEAD;
            }
            int attempt = attempts.merge(failure.location(), 1, Integer::sum);
            return attempt < maxAttempts ? IngestionFailureDecision.RETRY : IngestionFailureDecision.DEAD;
        }

        @Override
        public void resolve(UUID sourceId, String location) {
            resolved.add(location);
        }
    }

    private static final class InMemoryArticleStore implements ArticleStore {

        private final Set<String> articleKeys = new HashSet<>();
        private final Map<String, String> providerIdentities = new HashMap<>();
        private final List<UUID> deliveries = new ArrayList<>();
        private final ArticleIdentityPolicy identityPolicy = new ArticleIdentityPolicy();

        @Override
        public ArticleSaveResult save(UUID sourceId, UUID ingestionRunId, FetchedArticle fetchedArticle) {
            deliveries.add(ingestionRunId);
            var article = fetchedArticle.article();
            var urlKey = identityPolicy.urlHash(article.canonicalUrl());
            var providerKey = sourceId + "|" + article.providerExternalId();
            var existingKey = providerIdentities.get(providerKey);
            var articleKey = existingKey == null ? urlKey : existingKey;
            var outcome = articleKeys.add(articleKey) ? ArticleSaveOutcome.STORED : ArticleSaveOutcome.DUPLICATE;
            providerIdentities.putIfAbsent(providerKey, articleKey);
            var articleId = UUID.nameUUIDFromBytes(articleKey.getBytes(StandardCharsets.UTF_8));
            return new ArticleSaveResult(articleId, outcome);
        }
    }

    private static final class InMemoryRunStore implements IngestionRunStore {

        private final List<NewsFetchFailure> failures = new ArrayList<>();
        private final List<Throwable> runFailures = new ArrayList<>();
        private boolean runningElsewhere;

        @Override
        public UUID start(UUID sourceId, NewsQuery query, UUID correlationId) {
            if (runningElsewhere) throw new IngestionAlreadyRunningException(sourceId.toString());
            return UUID.randomUUID();
        }

        @Override
        public void recordFailure(UUID runId, NewsFetchFailure failure) {
            failures.add(failure);
        }

        @Override
        public void complete(UUID runId, int discovered, int stored, int duplicates, int failed) {}

        @Override
        public void fail(UUID runId, Throwable failure) {
            runFailures.add(failure);
        }
    }
}
