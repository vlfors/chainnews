package dev.vlfors.chainnews.ingestion.internal.adapter.web;

import dev.vlfors.chainnews.ingestion.internal.application.IngestArticle;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleSaveOutcome;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Manual HTTP entry point that delegates all persistence to IngestArticle. */
@RestController
@RequestMapping("/api/v1/articles")
@Profile("!prod & !production")
@ConditionalOnProperty(prefix = "chainnews.ingestion", name = "manual-http-enabled", havingValue = "true")
class ArticleIngestionController {

    private final IngestArticle ingestArticle;

    ArticleIngestionController(IngestArticle ingestArticle) {
        this.ingestArticle = ingestArticle;
    }

    @PostMapping
    ResponseEntity<ManualArticleResponse> ingest(@RequestBody ManualArticleRequest request) {
        var outcome = ingestArticle.execute(
                request.sourceId(), request.ingestionRunId(), request.correlationId(), request.toFetchedArticle());
        var status = outcome == ArticleSaveOutcome.STORED ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(new ManualArticleResponse(outcome, request.correlationId()));
    }
}
