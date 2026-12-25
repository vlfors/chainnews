package dev.vlfors.chainnews.events.internal.adapter.web;

import dev.vlfors.chainnews.events.internal.adapter.messaging.ArticleReextractionRequests;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.Map;

/**
 * {@code POST /api/v1/admin/events/reextraction?maxArticles=300&budgetUsd=2}: queues re-extraction
 * of articles extracted with an older fingerprint and reports what was queued and what is left.
 */
@RestController
@RequestMapping(ArticleReextractionAdminController.PATH)
@Profile("!prod & !production")
@ConditionalOnProperty(
        prefix = "chainnews.events.extraction",
        name = {"enabled", "reextraction-admin.enabled"},
        havingValue = "true")
class ArticleReextractionAdminController {
    static final String PATH = "/api/v1/admin/events/reextraction";

    private final ArticleReextractionRequests requests;
    private final boolean propositionsV2;
    private final MeterRegistry registry;

    ArticleReextractionAdminController(
            ArticleReextractionRequests requests,
            @Value("${chainnews.events.extraction.propositions-v2-enabled:false}") boolean propositionsV2,
            MeterRegistry registry) {
        this.requests = requests;
        this.propositionsV2 = propositionsV2;
        this.registry = registry;
    }

    @PostMapping
    ArticleReextractionRequests.Result request(@RequestParam int maxArticles, @RequestParam BigDecimal budgetUsd) {
        return requests.request(maxArticles, budgetUsd);
    }

    /** Bounded, idempotent re-extraction onto the proposition contract. Progress is the returned counts. */
    @PostMapping("/propositions")
    ArticleReextractionRequests.Result propositions(@RequestParam int maxArticles, @RequestParam BigDecimal budgetUsd) {
        var result = requests.requestPropositionBackfill(maxArticles, budgetUsd, propositionsV2);
        registry.counter("proposition_reextraction_articles", "stoppedBy", result.stoppedBy())
                .increment(result.queued());
        return result;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalid(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().body(Map.of("error", exception.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<Map<String, String>> refused(IllegalStateException exception) {
        return ResponseEntity.status(409).body(Map.of("error", exception.getMessage()));
    }
}
