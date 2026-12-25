package dev.vlfors.chainnews.ingestion.internal.adapter.google;

import com.rometools.rome.io.SyndFeedInput;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Explicit, networked phase-one corpus harvest. It never starts the application,
 * writes to PostgreSQL/Kafka, or calls a model provider.
 */
class GoogleNewsRealCorpusHarvestLiveIT {

    private static final String OUTPUT_ENV = "CHAINNEWS_PHASE1_CORPUS_OUTPUT";
    private static final String QUERY = "bitcoin OR ethereum OR cryptocurrency";
    private static final int TARGET = 42;
    private static final int RESOLUTION_CANDIDATES = 90;
    private static final int MAX_RESPONSE_BYTES = 5 * 1024 * 1024;
    private static final int MIN_CONTENT_CHARS = 600;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern CAUSAL_MARKERS =
            Pattern.compile("(?i)\\b(after|amid|because|caus(?:e|ed|es|ing)|due to|following|lead(?:s|ing)? to|"
                    + "prompt(?:s|ed)?|trigger(?:s|ed)?|drive(?:s|n)?|boost(?:s|ed)?|"
                    + "send(?:s)?|push(?:es|ed)?|spark(?:s|ed)?|result(?:s|ed)? in|"
                    + "approval|ban|bill|regulat(?:ion|or|ory)|hack|exploit|breach|"
                    + "outage|deal|acquisition|launch|upgrade|rally|drop(?:s|ped)?|"
                    + "rise(?:s|n)?|jump(?:s|ed)?|fall(?:s|en)?|surge(?:s|d)?)\\b");

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient publisherHttp = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    @Test
    void harvestFrozenRealCryptoCorpusWithoutStartingThePipeline() throws Exception {
        var outputValue = System.getenv(OUTPUT_ENV);
        Assumptions.assumeTrue(
                outputValue != null && !outputValue.isBlank(),
                OUTPUT_ENV + " is required for the explicit live harvest");

        var output = Path.of(outputValue).toAbsolutePath().normalize();
        assertThat(output.getParent()).isNotNull().exists();

        var rssUri = new GoogleNewsUrlBuilder().build(NewsQuery.us(QUERY));
        var entries = fetchFeed(rssUri).stream().limit(RESOLUTION_CANDIDATES).toList();
        var resolver = resolver();
        var resolutions = resolver.resolveAll(
                entries.stream().map(FeedEntry::googleNewsUrl).toList(), "en", "US");

        var resolved = new ArrayList<ResolvedEntry>();
        var failures = new ArrayList<Map<String, Object>>();
        for (int index = 0; index < entries.size(); index++) {
            var entry = entries.get(index);
            var resolution = resolutions.get(index);
            if (resolution.isResolved()) {
                resolved.add(new ResolvedEntry(entry, resolution.publisherUrl()));
            } else {
                failures.add(failure(entry, "URL_RESOLUTION", resolution.failureReason()));
            }
        }

        var downloaded = download(resolved, failures);
        var deduplicated = deduplicate(downloaded);
        var selected = deduplicated.stream()
                .sorted(Comparator.comparingInt(Article::causalScore)
                        .reversed()
                        .thenComparing(Article::publishedAt)
                        .thenComparing(Article::canonicalUrl))
                .limit(TARGET)
                .sorted(Comparator.comparing(Article::publishedAt).thenComparing(Article::canonicalUrl))
                .toList();

        assertThat(selected).as("accessible, unique real articles").hasSize(TARGET);

        var articleRows = new ArrayList<Map<String, Object>>();
        for (int index = 0; index < selected.size(); index++) {
            var article = selected.get(index);
            var row = new LinkedHashMap<String, Object>();
            row.put("index", index + 1);
            row.put("title", article.title());
            row.put("publisher", article.publisher());
            row.put("publishedAt", article.publishedAt().toString());
            row.put("googleNewsUrl", article.googleNewsUrl());
            row.put("publisherUrl", article.publisherUrl());
            row.put("canonicalUrl", article.canonicalUrl());
            row.put("contentSha256", article.contentSha256());
            row.put("contentChars", article.content().length());
            row.put("causalMarkerCount", article.causalScore());
            row.put("content", article.content());
            articleRows.add(row);
        }

        var corpusSha = sha256(selected.stream()
                .map(article -> article.canonicalUrl() + "|" + article.contentSha256())
                .reduce("", (left, right) -> left + "\n" + right));
        var report = new LinkedHashMap<String, Object>();
        report.put("schemaVersion", "chainnews-real-corpus-v1");
        report.put("purpose", "chain-seeking-real-news-e2e-phase-1");
        report.put("generatedAt", Instant.now().toString());
        report.put("query", QUERY);
        report.put("rssUrl", rssUri.toASCIIString());
        report.put("targetArticles", TARGET);
        report.put("feedCandidates", entries.size());
        report.put("resolvedPublisherUrls", resolved.size());
        report.put("downloadedPublisherTexts", downloaded.size());
        report.put("deduplicatedPublisherTexts", deduplicated.size());
        report.put("selectedArticles", selected.size());
        report.put("corpusSha256", corpusSha);
        report.put(
                "selectionPolicy",
                Map.of(
                        "realPublisherTextRequired",
                        true,
                        "minimumContentChars",
                        MIN_CONTENT_CHARS,
                        "deduplication",
                        "canonical URL, normalized title, content SHA-256",
                        "ranking",
                        "causal-marker count descending; final corpus ordered by publication time"));
        report.put(
                "pipelineIsolation",
                Map.of(
                        "applicationStarted", false,
                        "databaseWrites", false,
                        "kafkaWrites", false,
                        "modelCalls", false));
        report.put("failures", failures);
        report.put("articles", articleRows);

        Files.writeString(output, json.writeValueAsString(report), StandardCharsets.UTF_8);
    }

    @Test
    void keepsFirstArticleWhenUrlNormalizedTitleOrContentRepeats() {
        var first = fixtureArticle("first", "Bitcoin rises - Example Press", "The original article body.");
        var sameUrl = fixtureArticle("first", "An updated headline", "Different content at the same URL.");
        var sameTitle = fixtureArticle("changed-url", "  BITCOIN   RISES - EXAMPLE PRESS  ", "Different article body.");
        var sameContent = fixtureArticle("reprint", "An alternate headline", first.content());
        var unique = fixtureArticle("another-story", "Ethereum fees fall", "An unrelated article body.");

        assertThat(deduplicate(List.of(first, sameUrl, sameTitle, sameContent, unique)))
                .containsExactly(first, unique);
    }

    private static Article fixtureArticle(String slug, String title, String content) {
        var url = "https://publisher.test/articles/" + slug;
        return new Article(
                title,
                "Example Press",
                Instant.EPOCH,
                "https://news.google.test/rss/" + slug,
                url,
                url,
                content,
                sha256(content),
                0);
    }

    private List<FeedEntry> fetchFeed(URI rssUri) throws Exception {
        var request = HttpRequest.newBuilder(rssUri)
                .timeout(Duration.ofSeconds(30))
                .header(HttpHeaders.USER_AGENT, "ChainNews/0.1 (+news-ingestion)")
                .GET()
                .build();
        var response = publisherHttp.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).isBetween(200, 299);
        var feed = new SyndFeedInput().build(new StringReader(response.body()));
        var entries = new ArrayList<FeedEntry>();
        for (var item : feed.getEntries()) {
            if (item.getLink() == null || item.getPublishedDate() == null) continue;
            var source = item.getSource();
            entries.add(new FeedEntry(
                    item.getTitle(),
                    source == null || source.getTitle() == null ? "UNKNOWN" : source.getTitle(),
                    item.getPublishedDate().toInstant(),
                    URI.create(item.getLink())));
        }
        return entries;
    }

    private BatchExecuteGoogleNewsUrlResolver resolver() {
        var properties = new GoogleNewsRssProperties(
                Duration.ofSeconds(10), Duration.ofSeconds(30), 100, Duration.ofMillis(250), 3, Duration.ofSeconds(2));
        var http = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(properties.readTimeout());
        var client = RestClient.builder()
                .requestFactory(factory)
                .defaultHeader(HttpHeaders.ACCEPT, "application/rss+xml, application/xml, text/html;q=0.9, */*;q=0.8")
                .defaultHeader(HttpHeaders.USER_AGENT, "ChainNews/0.1 (+news-ingestion)")
                .build();
        return new BatchExecuteGoogleNewsUrlResolver(client, json, properties);
    }

    private List<Article> download(List<ResolvedEntry> entries, List<Map<String, Object>> failures)
            throws InterruptedException {
        try (var executor = Executors.newFixedThreadPool(6)) {
            var tasks = entries.stream()
                    .<Callable<DownloadResult>>map(entry -> () -> download(entry))
                    .toList();
            var results = executor.invokeAll(tasks);
            var articles = new ArrayList<Article>();
            for (var future : results) {
                try {
                    var result = future.get();
                    if (result.article() != null) articles.add(result.article());
                    else failures.add(result.failure());
                } catch (Exception exception) {
                    failures.add(Map.of(
                            "stage",
                            "PUBLISHER_FETCH",
                            "reason",
                            exception.getClass().getSimpleName()));
                }
            }
            return articles;
        }
    }

    private DownloadResult download(ResolvedEntry resolved) {
        var entry = resolved.entry();
        try {
            var request = HttpRequest.newBuilder(resolved.publisherUrl())
                    .timeout(Duration.ofSeconds(30))
                    .header(HttpHeaders.USER_AGENT, "ChainNews/0.1 (+news-ingestion)")
                    .GET()
                    .build();
            var response = publisherHttp.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() < 200 || response.statusCode() > 299) {
                return DownloadResult.failed(failure(entry, "PUBLISHER_FETCH", "HTTP_" + response.statusCode()));
            }
            if (response.body().length > MAX_RESPONSE_BYTES) {
                return DownloadResult.failed(failure(entry, "PUBLISHER_FETCH", "BODY_TOO_LARGE"));
            }
            var document = Jsoup.parse(
                    new String(response.body(), StandardCharsets.UTF_8),
                    response.uri().toASCIIString());
            document.select("script,style,noscript,nav,header,footer,aside,form")
                    .remove();
            var content = extractContent(document);
            if (content.length() < MIN_CONTENT_CHARS) {
                return DownloadResult.failed(failure(entry, "PUBLISHER_CONTENT", "CONTENT_TOO_SHORT"));
            }
            var copyrightAt = content.indexOf("Copyright ©");
            if (copyrightAt >= 0 && copyrightAt < MIN_CONTENT_CHARS) {
                return DownloadResult.failed(failure(entry, "PUBLISHER_CONTENT", "PAYWALL_TEASER"));
            }
            var canonical = canonicalUrl(document, response.uri());
            var combined = entry.title() + " " + content;
            var markers = (int) CAUSAL_MARKERS.matcher(combined).results().count();
            return DownloadResult.ok(new Article(
                    entry.title(),
                    entry.publisher(),
                    entry.publishedAt(),
                    entry.googleNewsUrl().toASCIIString(),
                    resolved.publisherUrl().toASCIIString(),
                    canonical.toASCIIString(),
                    content,
                    sha256(content),
                    markers));
        } catch (Exception exception) {
            return DownloadResult.failed(
                    failure(entry, "PUBLISHER_FETCH", exception.getClass().getSimpleName()));
        }
    }

    private String extractContent(Document document) {
        Element selected = longest(document.select("[itemprop=articleBody]"));
        if (textLength(selected) < MIN_CONTENT_CHARS) selected = longest(document.select("article"));
        if (textLength(selected) < MIN_CONTENT_CHARS) selected = document.selectFirst("main");
        if (textLength(selected) < MIN_CONTENT_CHARS) selected = document.body();
        return selected == null ? "" : normalize(selected.text());
    }

    private URI canonicalUrl(Document document, URI fallback) {
        var canonical = document.selectFirst("link[rel~=(?i)canonical][href]");
        if (canonical == null || canonical.absUrl("href").isBlank()) return fallback;
        try {
            var candidate = URI.create(canonical.absUrl("href"));
            if (candidate.getHost() != null
                    && fallback.getHost() != null
                    && withoutWww(candidate.getHost()).equalsIgnoreCase(withoutWww(fallback.getHost()))) {
                return candidate;
            }
        } catch (IllegalArgumentException ignored) {
            // The final publisher URL remains the stable fallback.
        }
        return fallback;
    }

    private List<Article> deduplicate(List<Article> articles) {
        var urls = new HashSet<String>();
        var titles = new HashSet<String>();
        var contents = new HashSet<String>();
        return articles.stream()
                .filter(article -> urls.add(article.canonicalUrl()))
                .filter(article -> titles.add(normalizedTitle(article)))
                .filter(article -> contents.add(article.contentSha256()))
                .toList();
    }

    private String normalizedTitle(Article article) {
        var title = normalize(article.title());
        var suffix = " - " + normalize(article.publisher());
        if (title.toLowerCase(Locale.ROOT).endsWith(suffix.toLowerCase(Locale.ROOT))) {
            title = title.substring(0, title.length() - suffix.length());
        }
        return title.toLowerCase(Locale.ROOT);
    }

    private Map<String, Object> failure(FeedEntry entry, String stage, String reason) {
        return Map.of(
                "title",
                entry.title(),
                "publisher",
                entry.publisher(),
                "stage",
                stage,
                "reason",
                reason == null ? "UNKNOWN" : reason);
    }

    private Element longest(List<Element> elements) {
        return elements.stream().max(Comparator.comparingInt(this::textLength)).orElse(null);
    }

    private int textLength(Element element) {
        return element == null ? 0 : normalize(element.text()).length();
    }

    private String normalize(String value) {
        return WHITESPACE.matcher(value == null ? "" : value.strip()).replaceAll(" ");
    }

    private String withoutWww(String value) {
        return value.replaceFirst("(?i)^www\\.", "");
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private record FeedEntry(String title, String publisher, Instant publishedAt, URI googleNewsUrl) {}

    private record ResolvedEntry(FeedEntry entry, URI publisherUrl) {}

    private record Article(
            String title,
            String publisher,
            Instant publishedAt,
            String googleNewsUrl,
            String publisherUrl,
            String canonicalUrl,
            String content,
            String contentSha256,
            int causalScore) {}

    private record DownloadResult(Article article, Map<String, Object> failure) {
        static DownloadResult ok(Article article) {
            return new DownloadResult(article, null);
        }

        static DownloadResult failed(Map<String, Object> failure) {
            return new DownloadResult(null, failure);
        }
    }
}
