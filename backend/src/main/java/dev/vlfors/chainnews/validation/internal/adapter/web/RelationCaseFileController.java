package dev.vlfors.chainnews.validation.internal.adapter.web;

import dev.vlfors.chainnews.validation.acceptedrelations.RelationCaseFile;
import dev.vlfors.chainnews.validation.acceptedrelations.RelationCaseFileReader;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Read-only causal case file of a relation; it never changes a decision and never reads Neo4j. */
@RestController
class RelationCaseFileController {
    private final RelationCaseFileReader reader;

    RelationCaseFileController(RelationCaseFileReader reader) {
        this.reader = reader;
    }

    @GetMapping("/api/v1/relations/{relationId}")
    ResponseEntity<RelationCaseFile> caseFile(@PathVariable UUID relationId) {
        return ResponseEntity.of(reader.find(relationId));
    }
}
