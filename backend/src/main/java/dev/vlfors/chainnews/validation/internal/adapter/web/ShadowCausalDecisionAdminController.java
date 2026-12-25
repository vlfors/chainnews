package dev.vlfors.chainnews.validation.internal.adapter.web;

import dev.vlfors.chainnews.validation.internal.application.decision.PublishShadowCausalDecisions;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

/** Explicit operator redrive used when an alpha environment moves from shadow to edge publication. */
@RestController
@RequestMapping(ShadowCausalDecisionAdminController.PATH)
@ConditionalOnProperty(prefix = "chainnews.validation.shadow-promotion-admin", name = "enabled", havingValue = "true")
class ShadowCausalDecisionAdminController {
    static final String PATH = "/api/v1/admin/relations/shadow-promotions";

    private final PublishShadowCausalDecisions publish;

    ShadowCausalDecisionAdminController(PublishShadowCausalDecisions publish) {
        this.publish = publish;
    }

    @PostMapping
    PublishShadowCausalDecisions.Result publish(@RequestParam(defaultValue = "100") int limit) {
        return publish.publish(limit, UUID.randomUUID());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalid(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().body(Map.of("error", exception.getMessage()));
    }
}
