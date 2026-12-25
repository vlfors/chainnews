package dev.vlfors.chainnews.llmbudget.internal.adapter.web;

import dev.vlfors.chainnews.llmbudget.admission.PaidRunControl;
import dev.vlfors.chainnews.llmbudget.admission.PaidRunSnapshot;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.security.Principal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping(PaidRunAdminController.PATH)
@Profile("!prod & !production")
@ConditionalOnProperty(
        prefix = "chainnews.paid-budget",
        name = {"enabled", "admin-enabled"},
        havingValue = "true")
class PaidRunAdminController {
    static final String PATH = "/api/v1/admin/paid-runs";
    private final PaidRunControl runs;

    PaidRunAdminController(PaidRunControl runs) {
        this.runs = runs;
    }

    @PostMapping
    PaidRunSnapshot start(@RequestParam(required = false) String label, Principal principal) {
        var effective = label == null || label.isBlank() ? "manual:" + Instant.now() : label;
        return runs.start(effective, actor(principal));
    }

    @GetMapping("/current")
    ResponseEntity<PaidRunSnapshot> current() {
        return runs.current()
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping("/{runId}")
    ResponseEntity<PaidRunSnapshot> find(@PathVariable UUID runId) {
        return runs.find(runId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @PostMapping("/{runId}/stop")
    PaidRunSnapshot stop(@PathVariable UUID runId, @RequestParam String reason, Principal principal) {
        return runs.stop(runId, reason, actor(principal));
    }

    @PostMapping("/{runId}/resume")
    PaidRunSnapshot resume(@PathVariable UUID runId, Principal principal) {
        return runs.resume(runId, actor(principal));
    }

    @PostMapping("/{runId}/close")
    PaidRunSnapshot close(@PathVariable UUID runId, Principal principal) {
        return runs.close(runId, actor(principal));
    }

    @PostMapping("/{runId}/reconcile")
    PaidRunSnapshot reconcile(@PathVariable UUID runId, @RequestParam BigDecimal providerUsd, Principal principal) {
        return runs.reconcile(runId, providerUsd, actor(principal));
    }

    @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class})
    ResponseEntity<Map<String, String>> invalid(RuntimeException failure) {
        return ResponseEntity.badRequest().body(Map.of("error", failure.getMessage()));
    }

    private static String actor(Principal principal) {
        return principal == null ? "unknown-operator" : principal.getName();
    }
}
