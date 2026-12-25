package dev.vlfors.chainnews.events.knowledgehypotheses;

import java.util.List;
import java.util.UUID;

/** Read-only enrichment input. Implementations must never return non-VERIFIED proposals. */
public interface VerifiedKnowledgeReader {
    VerifiedKnowledgeReader NONE = (kind, id) -> List.of();

    List<KnowledgeHypothesis> findVerified(KnowledgeHypothesis.SubjectKind subjectKind, UUID subjectId);
}
