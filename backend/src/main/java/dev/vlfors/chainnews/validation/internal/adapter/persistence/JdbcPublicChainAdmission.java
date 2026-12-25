package dev.vlfors.chainnews.validation.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathCompleted;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Records candidates only from the workflow's exact supported review and its case evidence. */
final class JdbcPublicChainAdmission {
    private final JdbcClient jdbc;

    JdbcPublicChainAdmission(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void admit(MediatedCausalPath path, List<CausalPathCompleted.Step> steps) {
        var members = members(path, steps);
        if (members.isEmpty() || recorded(path)) {
            return;
        }
        // Serialize with writes of the exact decisions' publication states. Those writes can
        // also activate a pending candidate, including promotions after a workflow completes.
        lockHypotheses(steps);
        var accepted = new ArrayList<AcceptedLeg>();
        for (var step : steps) {
            var decision = verify(step);
            if (decision.isEmpty()) {
                return;
            }
            accepted.add(decision.orElseThrow());
        }
        persist(path, members, accepted);
    }

    private boolean recorded(MediatedCausalPath path) {
        return jdbc.sql("""
                SELECT EXISTS (
                    SELECT 1 FROM public_causal_chain_versions WHERE path_id = :id AND path_version = :version
                )
                """)
                .param("id", path.pathId())
                .param("version", path.pathVersion())
                .query(Boolean.class)
                .single();
    }

    private void lockHypotheses(List<CausalPathCompleted.Step> steps) {
        jdbc.sql("""
                SELECT hypothesis.hypothesis_id
                FROM relation_hypotheses hypothesis
                WHERE EXISTS (
                    SELECT 1 FROM causal_decisions decision
                    WHERE decision.hypothesis_id = hypothesis.hypothesis_id AND decision.review_id IN (:reviews)
                )
                ORDER BY hypothesis.hypothesis_id
                FOR UPDATE
                """)
                .param(
                        "reviews",
                        steps.stream().map(CausalPathCompleted.Step::reviewId).toList())
                .query(UUID.class)
                .list();
    }

    private Optional<AcceptedLeg> verify(CausalPathCompleted.Step step) {
        var proofs = jdbc.sql("""
                SELECT * FROM public_causal_chain_review_proofs(:review, :candidate, :source, :target)
                """)
                .param("review", step.reviewId())
                .param("candidate", step.candidateId())
                .param("source", step.causeEventId())
                .param("target", step.effectEventId())
                .query((row, number) -> new Proof(
                        row.getObject("decision_id", UUID.class),
                        row.getLong("decision_version"),
                        row.getString("evidence_id"),
                        row.getObject("mention_id", UUID.class),
                        row.getObject("article_id", UUID.class),
                        row.getObject("event_id", UUID.class)))
                .list();
        return proofs.isEmpty() ? Optional.empty() : Optional.of(new AcceptedLeg(step, proofs));
    }

    private void persist(MediatedCausalPath path, List<UUID> members, List<AcceptedLeg> legs) {
        jdbc.sql("""
                INSERT INTO public_causal_chain_versions
                    (path_id, path_version, source_event_id, target_event_id, step_count)
                VALUES (:id, :version, :source, :target, :count)
                """)
                .param("id", path.pathId())
                .param("version", path.pathVersion())
                .param("source", path.sourceEventId())
                .param("target", path.targetEventId())
                .param("count", legs.size())
                .update();
        for (int position = 0; position < members.size(); position++) {
            var role = position == 0 ? "SOURCE" : position == members.size() - 1 ? "TARGET" : "INTERMEDIATE";
            jdbc.sql("""
                    INSERT INTO public_causal_chain_members (path_id, path_version, event_id, position, role)
                    VALUES (:id, :version, :event, :position, :role)
                    """)
                    .param("id", path.pathId())
                    .param("version", path.pathVersion())
                    .param("event", members.get(position))
                    .param("position", position)
                    .param("role", role)
                    .update();
        }
        legs.forEach(leg -> persistLeg(path, leg));
        jdbc.sql("SELECT activate_public_causal_chain(:id, :version, statement_timestamp())")
                .param("id", path.pathId())
                .param("version", path.pathVersion())
                .query((row, number) -> true)
                .single();
    }

    private void persistLeg(MediatedCausalPath path, AcceptedLeg leg) {
        jdbc.sql("""
                INSERT INTO public_causal_chain_legs
                    (path_id, path_version, position, source_event_id, target_event_id, decision_id, decision_version)
                VALUES (:id, :version, :position, :source, :target, :decision, :decisionVersion)
                """)
                .param("id", path.pathId())
                .param("version", path.pathVersion())
                .param("position", leg.step().position())
                .param("source", leg.step().causeEventId())
                .param("target", leg.step().effectEventId())
                .param("decision", leg.proofs().getFirst().decisionId())
                .param("decisionVersion", leg.proofs().getFirst().decisionVersion())
                .update();
        for (var proof : leg.proofs()) {
            jdbc.sql("""
                    INSERT INTO public_causal_chain_evidence
                        (path_id, path_version, position, evidence_id, mention_id, article_id, event_id)
                    VALUES (:id, :version, :position, :evidence, :mention, :article, :event)
                    """)
                    .param("id", path.pathId())
                    .param("version", path.pathVersion())
                    .param("position", leg.step().position())
                    .param("evidence", proof.evidenceId())
                    .param("mention", proof.mentionId())
                    .param("article", proof.articleId())
                    .param("event", proof.eventId(), Types.OTHER)
                    .update();
        }
    }

    private static List<UUID> members(MediatedCausalPath path, List<CausalPathCompleted.Step> steps) {
        if (path.mediation() != MediatedCausalPath.Mediation.MEDIATED
                || steps.size() != path.steps().size()
                || steps.size() < 2
                || steps.size() > 4) {
            return List.of();
        }
        var members = new ArrayList<UUID>();
        members.add(path.sourceEventId());
        for (var step : steps) {
            if (step.position() != members.size()
                    || !"SUPPORTED".equals(step.evidenceLevel())
                    || !members.getLast().equals(step.causeEventId())
                    || members.contains(step.effectEventId())) {
                return List.of();
            }
            members.add(step.effectEventId());
        }
        return members.getLast().equals(path.targetEventId()) ? members : List.of();
    }

    private record Proof(
            UUID decisionId, long decisionVersion, String evidenceId, UUID mentionId, UUID articleId, UUID eventId) {}

    private record AcceptedLeg(CausalPathCompleted.Step step, List<Proof> proofs) {}
}
