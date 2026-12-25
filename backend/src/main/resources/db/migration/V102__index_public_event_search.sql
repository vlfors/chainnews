CREATE VIEW event_public_query_evidence AS
SELECT assignment.event_id, mention.id AS mention_id, extraction.article_id, source.code AS source_code
FROM event_mention_assignments assignment
JOIN event_mention_assignment_versions decision
  ON decision.mention_id = assignment.mention_id AND decision.event_id = assignment.event_id
 AND decision.current AND decision.state = 'ASSIGNED'
JOIN event_mentions mention ON mention.id = assignment.mention_id
JOIN event_extraction_runs extraction ON extraction.id = mention.extraction_run_id
JOIN article_deliveries delivery ON delivery.article_id = extraction.article_id AND delivery.outcome = 'STORED'
JOIN ingestion_runs ingestion ON ingestion.id = delivery.ingestion_run_id
JOIN news_sources source ON source.id = ingestion.source_id AND source.enabled
WHERE assignment.active
  AND mention.modality IN ('PLANNED', 'ONGOING', 'OCCURRED')
  AND NOT EXISTS (SELECT 1 FROM event_extraction_run_supersessions supersession
                  WHERE supersession.superseded_run_id = extraction.id);

CREATE VIEW event_public_query_entities AS
SELECT evidence.event_id, evidence.source_code, entity.id AS entity_id
FROM event_public_query_evidence evidence
JOIN LATERAL (
    SELECT run.id
    FROM mention_entity_resolution_runs run
    WHERE run.mention_id = evidence.mention_id
    ORDER BY run.created_at DESC, run.id DESC
    LIMIT 1
) latest ON TRUE
JOIN mention_entity_resolutions resolution ON resolution.run_id = latest.id AND resolution.status = 'RESOLVED'
JOIN entities entity ON entity.id = resolution.selected_entity_id AND entity.status = 'CANONICAL';

CREATE INDEX events_public_created_idx ON events (created_at DESC, id DESC)
    WHERE identity_status = 'CONFIRMED' AND consistency_status = 'CONSISTENT';
CREATE INDEX events_public_type_terms_idx
    ON events USING GIN (to_tsvector('simple', replace(coalesce(canonical_type, ''), '_', ' ')))
    WHERE identity_status = 'CONFIRMED' AND consistency_status = 'CONSISTENT';
CREATE INDEX articles_public_title_terms_idx ON articles USING GIN (to_tsvector('simple', left(title, 512)));
CREATE INDEX entities_public_name_terms_idx
    ON entities USING GIN (to_tsvector('simple', left(canonical_name, 128))) WHERE status = 'CANONICAL';
CREATE INDEX entity_aliases_public_terms_idx
    ON entity_aliases USING GIN (to_tsvector('simple', left(alias, 128))) WHERE status = 'CONFIRMED';
CREATE INDEX mention_entity_public_resolution_idx
    ON mention_entity_resolutions (selected_entity_id, run_id) WHERE status = 'RESOLVED';
