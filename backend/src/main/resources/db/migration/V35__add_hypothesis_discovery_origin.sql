-- Discovery origin is part of the hypothesis snapshot. Historical rows keep SEARCH
-- unless the candidate selection that produced them recorded a more specific origin.
ALTER TABLE relation_hypothesis_discoveries DISABLE TRIGGER relation_hypothesis_discoveries_guard;

ALTER TABLE relation_hypothesis_discoveries
    ADD COLUMN origin VARCHAR(32);

UPDATE relation_hypothesis_discoveries AS discovery
SET origin = selection.origin
FROM causal_candidates AS candidate,
     candidate_selection_results AS selection
WHERE candidate.candidate_id = discovery.candidate_id
  AND selection.run_id = discovery.run_id
  AND selection.source_event_id = candidate.source_event_id
  AND selection.target_event_id = candidate.target_event_id;

UPDATE relation_hypothesis_discoveries
SET origin = 'SEARCH'
WHERE origin IS NULL;

ALTER TABLE relation_hypothesis_discoveries
    ALTER COLUMN origin SET NOT NULL,
    ALTER COLUMN origin SET DEFAULT 'SEARCH',
    ADD CONSTRAINT relation_hypothesis_discoveries_origin
        CHECK (origin IN ('SEARCH', 'ARTICLE_CLAIM', 'SEARCH+ARTICLE_CLAIM'));

ALTER TABLE relation_hypothesis_discoveries ENABLE TRIGGER relation_hypothesis_discoveries_guard;
