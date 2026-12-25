package dev.vlfors.chainnews.ingestion.internal.application;

import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleContentEnricher;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleSaveOutcome;
import dev.vlfors.chainnews.ingestion.internal.application.port.FetchedArticle;
import dev.vlfors.chainnews.ingestion.internal.application.port.IngestionCheckpointStore;
import dev.vlfors.chainnews.ingestion.internal.application.port.IngestionFailureDecision;
import dev.vlfors.chainnews.ingestion.internal.application.port.IngestionFailureStore;
import dev.vlfors.chainnews.ingestion.internal.application.port.IngestionRunStore;
import dev.vlfors.chainnews.ingestion.internal.application.port.IngestionTelemetry;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchFailure;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchFailureType;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceCatalog;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceRepository;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceDefinition;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsArticle;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsFetchRequest;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Orchestrates a complete provider ingestion run, including checkpoints, enrichment,
 * per-article failure handling, persistence, and run-level audit counters.
 */
@Service
public class FetchNews {

    private static final Logger LOG = LoggerFactory.getLogger(FetchNews.class);
    private static final Duration INITIAL_LOOKBACK = Duration.ofHours(24);
    private static final Duration CHECKPOINT_OVERLAP = Duration.ofMinutes(10);
    private static final String MDC_CORRELATION_ID = "correlationId";
    private static final String MDC_SOURCE = "ingestion.source";
    private static final String MDC_RUN_ID = "ingestion.runId";

    private final NewsSourceCatalog newsSourceCatalog;
    private final NewsSourceRegistry newsSourceRegistry;
    private final NewsSourceRepository newsSourceRepository;
    private final ArticleContentEnricher articleContentEnricher;
    private final IngestArticle ingestArticle;
    private final IngestionRunStore ingestionRunStore;
    private final IngestionCheckpointStore checkpointStore;
    private final IngestionFailureStore failureStore;
    private final Clock clock;
    private final IngestionTelemetry telemetry;
    private final Set<String> runningSourceCodes = ConcurrentHashMap.newKeySet();

    public FetchNews(
            NewsSourceCatalog newsSourceCatalog,
            NewsSourceRegistry newsSourceRegistry,
            NewsSourceRepository newsSourceRepository,
            ArticleContentEnricher articleContentEnricher,
            IngestArticle ingestArticle,
            IngestionRunStore ingestionRunStore,
            IngestionCheckpointStore checkpointStore,
            IngestionFailureStore failureStore,
            Clock clock,
            IngestionTelemetry telemetry) {
        this.newsSourceCatalog = newsSourceCatalog;
        this.newsSourceRegistry = newsSourceRegistry;
        this.newsSourceRepository = newsSourceRepository;
        this.articleContentEnricher = articleContentEnricher;
        this.ingestArticle = ingestArticle;
        this.ingestionRunStore = ingestionRunStore;
        this.checkpointStore = checkpointStore;
        this.failureStore = failureStore;
        this.clock = clock;
        this.telemetry = telemetry;
    }

    public FetchNewsResult execute(String sourceCode, NewsQuery query) {
        var correlationId = UUID.randomUUID();
        try (var ignoredCorrelation = MDC.putCloseable(MDC_CORRELATION_ID, correlationId.toString())) {
            var source = newsSourceCatalog.requireAvailable(sourceCode);
            if (!runningSourceCodes.add(source.code())) {
                LOG.debug("News ingestion already running source={}", source.code());
                throw new IngestionAlreadyRunningException(source.code());
            }

            try (var ignoredSource = MDC.putCloseable(MDC_SOURCE, source.code())) {
                return executeOnce(source, query, correlationId);
            } finally {
                runningSourceCodes.remove(source.code());
            }
        }
    }

    private FetchNewsResult executeOnce(NewsSourceDefinition source, NewsQuery query, UUID correlationId) {
        var newsSource = newsSourceRegistry.require(source.adapterType());
        var sourceId = newsSourceRepository.registerAndRequireEnabled(source);
        var upperBound = clock.instant();
        var checkpoint = checkpointStore.find(sourceId, query);
        var lowerBound = checkpoint
                .map(found -> found.minus(CHECKPOINT_OVERLAP))
                .orElseGet(() -> upperBound.minus(INITIAL_LOOKBACK));
        if (!lowerBound.isBefore(upperBound)) {
            lowerBound = upperBound.minus(CHECKPOINT_OVERLAP);
        }
        UUID runId;
        try {
            runId = ingestionRunStore.start(sourceId, query, correlationId);
        } catch (IngestionAlreadyRunningException runningElsewhere) {
            // Another instance holds the single RUNNING slot of this source.
            throw new IngestionAlreadyRunningException(source.code());
        }
        MDC.put(MDC_RUN_ID, runId.toString());
        var startedAt = System.nanoTime();
        LOG.info(
                "News ingestion started source={} adapter={} query=\"{}\" language={} country={} window=[{}, {}] checkpoint={}",
                source.code(),
                source.adapterType(),
                query.query(),
                query.language(),
                query.country(),
                lowerBound,
                upperBound,
                checkpoint.map(Instant::toString).orElse("none"));

        try {
            var batch = newsSource.fetch(new NewsFetchRequest(query, lowerBound, upperBound));
            validateCompletedThrough(batch.completedThrough(), lowerBound, upperBound);
            int stored = 0;
            int duplicates = 0;
            int failed = batch.failures().size();
            int retryFailures = 0;
            int deadFailures = 0;
            var completedThrough = batch.completedThrough();

            for (var failure : batch.failures()) {
                telemetry.fetchFailure(source.code(), failure.type().name());
                ingestionRunStore.recordFailure(runId, failure);
                var decision = failureStore.record(runId, sourceId, failure);
                LOG.debug(
                        "News article failed location={} type={} decision={} reason={}",
                        failure.location(),
                        failure.type(),
                        decision,
                        failure.reason());
                if (decision == IngestionFailureDecision.RETRY) {
                    retryFailures++;
                    completedThrough = earliest(
                            completedThrough, failure.publishedAt() == null ? lowerBound : failure.publishedAt());
                } else {
                    deadFailures++;
                }
            }

            for (var fetchedArticle : batch.articles()) {
                var article = fetchedArticle.article();
                try {
                    var enrichedArticle = articleContentEnricher.enrich(source.code(), fetchedArticle);
                    var outcome = ingestArticle.execute(sourceId, runId, correlationId, enrichedArticle);
                    failureStore.resolve(sourceId, article.originalUrl().toASCIIString());
                    switch (outcome) {
                        case STORED -> stored++;
                        case DUPLICATE -> duplicates++;
                    }
                } catch (ArticleContentEnrichmentException exception) {
                    var decision = recordArticleFailure(runId, sourceId, article, exception.failureType(), exception);
                    if (decision == IngestionFailureDecision.RETRY) {
                        failed++;
                        retryFailures++;
                        completedThrough = earliest(completedThrough, article.publishedAt());
                    } else {
                        deadFailures++;
                        // Publisher text is out of reach for good: keep what the provider gave
                        // (title, snippet). The DEAD failure row records that the text is missing.
                        var outcome = ingestWithoutPublisherContent(
                                source.code(), sourceId, runId, correlationId, fetchedArticle);
                        if (outcome.isEmpty()) {
                            failed++;
                        } else {
                            switch (outcome.get()) {
                                case STORED -> stored++;
                                case DUPLICATE -> duplicates++;
                            }
                        }
                    }
                    LOG.warn(
                            "Could not enrich publisher article source={} providerExternalId={} url={} type={} decision={}",
                            source.code(),
                            article.providerExternalId(),
                            article.canonicalUrl(),
                            exception.failureType(),
                            decision,
                            exception);
                } catch (ArticleIdentityConflictException exception) {
                    failed++;
                    var decision = recordArticleFailure(
                            runId, sourceId, article, NewsFetchFailureType.IDENTITY_CONFLICT, exception);
                    if (decision == IngestionFailureDecision.RETRY) {
                        retryFailures++;
                        completedThrough = earliest(completedThrough, article.publishedAt());
                    } else {
                        deadFailures++;
                    }
                    LOG.warn(
                            "Article identity conflict source={} providerExternalId={} canonicalUrl={} decision={}",
                            source.code(),
                            article.providerExternalId(),
                            article.canonicalUrl(),
                            decision,
                            exception);
                } catch (DataIntegrityViolationException exception) {
                    failed++;
                    var decision = recordArticleFailure(
                            runId, sourceId, article, NewsFetchFailureType.INVALID_ARTICLE_DATA, exception);
                    if (decision == IngestionFailureDecision.RETRY) {
                        retryFailures++;
                        completedThrough = earliest(completedThrough, article.publishedAt());
                    } else {
                        deadFailures++;
                    }
                    LOG.warn(
                            "Article data violates persistence constraints source={} providerExternalId={} canonicalUrl={} decision={}",
                            source.code(),
                            article.providerExternalId(),
                            article.canonicalUrl(),
                            decision,
                            exception);
                } catch (TransientDataAccessException exception) {
                    failed++;
                    var decision = recordArticleFailure(
                            runId, sourceId, article, NewsFetchFailureType.PERSISTENCE_UNAVAILABLE, exception);
                    if (decision == IngestionFailureDecision.RETRY) {
                        retryFailures++;
                        completedThrough = earliest(completedThrough, article.publishedAt());
                    } else {
                        deadFailures++;
                    }
                    LOG.warn(
                            "Article persistence temporarily unavailable source={} providerExternalId={} canonicalUrl={} decision={}",
                            source.code(),
                            article.providerExternalId(),
                            article.canonicalUrl(),
                            decision,
                            exception);
                }
            }

            var result = new FetchNewsResult(batch.discovered(), stored, duplicates, failed);
            ingestionRunStore.complete(
                    runId, result.discovered(), result.stored(), result.duplicates(), result.failed());
            saveCheckpoint(source.code(), sourceId, query, checkpoint, completedThrough);
            if (completedThrough.isBefore(upperBound)) {
                LOG.info(
                        "News ingestion window partially completed source={} completedThrough={} upperBound={} retryFailures={}",
                        source.code(),
                        completedThrough,
                        upperBound,
                        retryFailures);
            }
            LOG.info(
                    "News ingestion finished source={} discovered={} stored={} duplicates={} failed={} retryFailures={} deadFailures={} completedThrough={} durationMs={}",
                    source.code(),
                    result.discovered(),
                    result.stored(),
                    result.duplicates(),
                    result.failed(),
                    retryFailures,
                    deadFailures,
                    completedThrough,
                    elapsedMillis(startedAt));
            return result;
        } catch (RuntimeException exception) {
            LOG.error(
                    "News ingestion failed source={} durationMs={}",
                    source.code(),
                    elapsedMillis(startedAt),
                    exception);
            markRunFailed(runId, exception);
            throw exception;
        } finally {
            MDC.remove(MDC_RUN_ID);
        }
    }

    private Optional<ArticleSaveOutcome> ingestWithoutPublisherContent(
            String sourceCode, UUID sourceId, UUID runId, UUID correlationId, FetchedArticle fetchedArticle) {
        var article = fetchedArticle.article();
        try {
            var outcome = ingestArticle.execute(sourceId, runId, correlationId, fetchedArticle);
            LOG.info(
                    "Article stored without publisher content source={} providerExternalId={} url={} outcome={}",
                    sourceCode,
                    article.providerExternalId(),
                    article.canonicalUrl(),
                    outcome);
            return Optional.of(outcome);
        } catch (RuntimeException exception) {
            LOG.warn(
                    "Could not store article without publisher content source={} providerExternalId={} url={}",
                    sourceCode,
                    article.providerExternalId(),
                    article.canonicalUrl(),
                    exception);
            return Optional.empty();
        }
    }

    private IngestionFailureDecision recordArticleFailure(
            UUID runId, UUID sourceId, NewsArticle article, NewsFetchFailureType type, RuntimeException exception) {
        var failure = new NewsFetchFailure(
                article.originalUrl().toASCIIString(),
                type,
                type + ": " + failureReason(exception),
                article.publishedAt());
        ingestionRunStore.recordFailure(runId, failure);
        return failureStore.record(runId, sourceId, failure);
    }

    private long elapsedMillis(long startedAtNanos) {
        return Duration.ofNanos(System.nanoTime() - startedAtNanos).toMillis();
    }

    private Instant earliest(Instant current, Instant candidate) {
        return candidate.isBefore(current) ? candidate : current;
    }

    private void saveCheckpoint(
            String sourceCode, UUID sourceId, NewsQuery query, Optional<Instant> previous, Instant upperBound) {
        try {
            checkpointStore.save(sourceId, query, upperBound);
            LOG.debug(
                    "News ingestion checkpoint saved sourceId={} previous={} requested={}",
                    sourceId,
                    previous.map(Instant::toString).orElse("none"),
                    upperBound);
        } catch (RuntimeException exception) {
            telemetry.checkpointSaveFailed(sourceCode);
            LOG.warn("Could not update ingestion checkpoint sourceId={} requested={}", sourceId, upperBound, exception);
        }
    }

    private void validateCompletedThrough(Instant completedThrough, Instant lowerBound, Instant upperBound) {
        if (completedThrough.isBefore(lowerBound) || completedThrough.isAfter(upperBound)) {
            throw new IllegalStateException("News source returned a checkpoint outside the requested interval");
        }
    }

    private void markRunFailed(UUID runId, RuntimeException originalFailure) {
        try {
            ingestionRunStore.fail(runId, originalFailure);
        } catch (RuntimeException persistenceFailure) {
            LOG.error(
                    "Could not mark news ingestion run as failed; it remains RUNNING runId={}",
                    runId,
                    persistenceFailure);
            originalFailure.addSuppressed(persistenceFailure);
        }
    }

    private String failureReason(RuntimeException exception) {
        if (exception.getMessage() == null || exception.getMessage().isBlank()) {
            return exception.getClass().getSimpleName();
        }
        return exception.getClass().getSimpleName() + ": " + exception.getMessage();
    }
}
