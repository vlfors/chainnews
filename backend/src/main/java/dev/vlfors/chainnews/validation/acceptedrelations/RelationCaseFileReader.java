package dev.vlfors.chainnews.validation.acceptedrelations;

import java.util.Optional;
import java.util.UUID;

/** Read-only full review context of a relation; never reads the graph. */
public interface RelationCaseFileReader {
    Optional<RelationCaseFile> find(UUID relationId);
}
