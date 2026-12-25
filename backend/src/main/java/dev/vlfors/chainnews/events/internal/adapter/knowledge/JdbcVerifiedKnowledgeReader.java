package dev.vlfors.chainnews.events.internal.adapter.knowledge;

import dev.vlfors.chainnews.events.knowledgehypotheses.KnowledgeHypothesis;
import dev.vlfors.chainnews.events.knowledgehypotheses.VerifiedKnowledgeReader;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;

@Repository
@ConditionalOnProperty(prefix = "chainnews.events", name = "knowledge-hypotheses-enabled", havingValue = "true")
class JdbcVerifiedKnowledgeReader implements VerifiedKnowledgeReader {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    JdbcVerifiedKnowledgeReader(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @Transactional(readOnly = true)
    public List<KnowledgeHypothesis> findVerified(KnowledgeHypothesis.SubjectKind subjectKind, UUID subjectId) {
        return jdbc
                .sql("""
                SELECT history.snapshot::text FROM knowledge_hypotheses current
                JOIN knowledge_hypothesis_versions history
                  ON history.hypothesis_id=current.hypothesis_id
                 AND history.hypothesis_version=current.hypothesis_version
                WHERE current.subject_kind=:kind AND current.subject_id=:id AND current.status='VERIFIED'
                ORDER BY current.relation_type,current.hypothesis_id
                """)
                .param("kind", subjectKind.name())
                .param("id", subjectId)
                .query(String.class)
                .list()
                .stream()
                .map(value -> json.readValue(value, KnowledgeHypothesis.class))
                .toList();
    }
}
