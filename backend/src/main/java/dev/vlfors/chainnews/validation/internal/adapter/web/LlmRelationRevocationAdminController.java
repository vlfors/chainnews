package dev.vlfors.chainnews.validation.internal.adapter.web;

import dev.vlfors.chainnews.validation.internal.application.decision.RevokeLlmRelations;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * {@code POST /api/v1/admin/relations/llm-revocations?limit=100[&reviewId=][&decidedFrom=][&decidedTo=]}:
 * rollback of production edges created by Terra/Sol verdicts. Repeat while {@code remaining} is true.
 */
@RestController
@RequestMapping(LlmRelationRevocationAdminController.PATH)
@ConditionalOnProperty(prefix = "chainnews.validation.llm-revocation-admin", name = "enabled", havingValue = "true")
class LlmRelationRevocationAdminController {
    static final String PATH = "/api/v1/admin/relations/llm-revocations";

    private final RevokeLlmRelations revoke;

    LlmRelationRevocationAdminController(RevokeLlmRelations revoke) {
        this.revoke = revoke;
    }

    @PostMapping
    RevokeLlmRelations.Result revoke(
            @RequestParam(defaultValue = "100") int limit,
            @RequestParam(required = false) UUID reviewId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant decidedFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant decidedTo) {
        return revoke.revoke(new RevokeLlmRelations.Filter(reviewId, decidedFrom, decidedTo, limit), UUID.randomUUID());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalid(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().body(Map.of("error", exception.getMessage()));
    }
}
