-- REL-111: independent discovery signals. Legacy origin strings remain for rollback and compatibility reads.

CREATE TABLE candidate_discovery_channels (
    run_id UUID NOT NULL,
    source_event_id UUID NOT NULL,
    target_event_id UUID NOT NULL,
    channel VARCHAR(32) NOT NULL,
    channel_version VARCHAR(100) NOT NULL,
    channel_rank INTEGER NOT NULL,
    score_components JSONB NOT NULL,
    quota_decision VARCHAR(32) NOT NULL,
    reason_codes JSONB NOT NULL,
    material_fingerprint CHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (run_id, source_event_id, channel, channel_version),
    CONSTRAINT candidate_discovery_channel_run_fk
        FOREIGN KEY (run_id, target_event_id) REFERENCES candidate_search_runs (run_id, target_event_id),
    CONSTRAINT candidate_discovery_channel_source_fk
        FOREIGN KEY (source_event_id) REFERENCES candidate_event_facts (event_id),
    CONSTRAINT candidate_discovery_channel_kind CHECK (
        channel IN ('ANCHOR', 'PROPOSITION', 'IMPACT_EXPOSURE')
    ),
    CONSTRAINT candidate_discovery_channel_version CHECK (btrim(channel_version) <> ''),
    CONSTRAINT candidate_discovery_channel_rank CHECK (channel_rank > 0),
    CONSTRAINT candidate_discovery_channel_scores CHECK (jsonb_typeof(score_components) = 'object'),
    CONSTRAINT candidate_discovery_channel_quota CHECK (
        quota_decision IN ('SELECTED', 'RETAINED_NOT_SELECTED')
    ),
    CONSTRAINT candidate_discovery_channel_reasons CHECK (jsonb_typeof(reason_codes) = 'array'),
    CONSTRAINT candidate_discovery_channel_hash CHECK (material_fingerprint ~ '^[0-9a-f]{64}$')
);

CREATE INDEX candidate_discovery_channels_pair_idx
    ON candidate_discovery_channels (target_event_id, source_event_id, run_id);
CREATE INDEX candidate_discovery_channels_funnel_idx
    ON candidate_discovery_channels (channel, channel_version, quota_decision, created_at);

-- Bound the migration-time backfill to active projections. Older retained audit rows are decoded
-- from their legacy origin on read and may be filled later in bounded pages.
INSERT INTO candidate_discovery_channels (
    run_id, source_event_id, target_event_id, channel, channel_version, channel_rank,
    score_components, quota_decision, reason_codes, material_fingerprint, created_at
)
SELECT selection.run_id, selection.source_event_id, selection.target_event_id,
       mapped.channel, mapped.channel_version, COALESCE(selection.rank, 2147483647),
       jsonb_build_object(
           'score', selection.score,
           'temporalProximityScore', selection.temporal_proximity_score,
           'entityOverlapScore', selection.entity_overlap_score,
           'typeCompatibilityScore', selection.type_compatibility_score,
           'sharedEntityCount', selection.shared_entity_count,
           'timeDistanceSeconds', selection.time_distance_seconds
       ),
       CASE selection.selection_status WHEN 'SELECTED' THEN 'SELECTED' ELSE 'RETAINED_NOT_SELECTED' END,
       selection.reason_codes,
       md5(selection.evaluation_fingerprint || '|' || mapped.channel || '|' || mapped.channel_version)
           || md5(mapped.channel_version || '|' || mapped.channel || '|' || selection.evaluation_fingerprint),
       selection.created_at
FROM candidate_selection_results selection
JOIN candidate_target_state state ON state.active_run_id = selection.run_id
CROSS JOIN LATERAL (
    SELECT 'ANCHOR'::varchar AS channel,
           CASE WHEN selection.origin LIKE '%UNKNOWN_TIME%' THEN 'anchor-unknown-time-v1'
                ELSE 'anchor-search-v1' END::varchar AS channel_version
    WHERE selection.origin LIKE '%SEARCH%' OR selection.origin LIKE '%UNKNOWN_TIME%'
    UNION ALL
    SELECT 'PROPOSITION',
           CASE WHEN selection.origin LIKE '%PROPOSITION_PENDING_BINDING%' THEN 'proposition-pending-binding-v1'
                WHEN selection.origin LIKE '%PROPOSITION%' THEN 'proposition-v2'
                ELSE 'legacy-article-claim-v1' END
    WHERE selection.origin LIKE '%ARTICLE_CLAIM%' OR selection.origin LIKE '%PROPOSITION%'
    UNION ALL
    SELECT 'IMPACT_EXPOSURE', 'impact-exposure-v1'
    WHERE selection.origin LIKE '%IMPACT_EXPOSURE%'
) mapped
ON CONFLICT DO NOTHING;

CREATE TABLE relation_hypothesis_discovery_channels (
    discovery_fingerprint CHAR(64) NOT NULL REFERENCES relation_hypothesis_discoveries (discovery_fingerprint),
    channel VARCHAR(32) NOT NULL,
    channel_version VARCHAR(100) NOT NULL,
    channel_rank INTEGER NOT NULL,
    score_components JSONB NOT NULL,
    quota_decision VARCHAR(32) NOT NULL,
    reason_codes JSONB NOT NULL,
    material_fingerprint CHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (discovery_fingerprint, channel, channel_version),
    CONSTRAINT relation_discovery_channel_kind CHECK (
        channel IN ('ANCHOR', 'PROPOSITION', 'IMPACT_EXPOSURE')
    ),
    CONSTRAINT relation_discovery_channel_rank CHECK (channel_rank > 0),
    CONSTRAINT relation_discovery_channel_scores CHECK (jsonb_typeof(score_components) = 'object'),
    CONSTRAINT relation_discovery_channel_quota CHECK (
        quota_decision IN ('SELECTED', 'RETAINED_NOT_SELECTED')
    ),
    CONSTRAINT relation_discovery_channel_reasons CHECK (jsonb_typeof(reason_codes) = 'array'),
    CONSTRAINT relation_discovery_channel_hash CHECK (material_fingerprint ~ '^[0-9a-f]{64}$')
);

CREATE TRIGGER relation_hypothesis_discovery_channels_guard
    BEFORE UPDATE OR DELETE ON relation_hypothesis_discovery_channels
    FOR EACH ROW EXECUTE FUNCTION relation_hypothesis_discoveries_append_only();

INSERT INTO relation_hypothesis_discovery_channels (
    discovery_fingerprint, channel, channel_version, channel_rank, score_components,
    quota_decision, reason_codes, material_fingerprint, created_at
)
SELECT discovery.discovery_fingerprint, channel.channel, channel.channel_version, channel.channel_rank,
       channel.score_components, channel.quota_decision, channel.reason_codes,
       channel.material_fingerprint, discovery.discovered_at
FROM relation_hypothesis_discoveries discovery
JOIN relation_hypotheses hypothesis ON hypothesis.hypothesis_id = discovery.hypothesis_id
JOIN candidate_discovery_channels channel
  ON channel.run_id = discovery.run_id
 AND channel.source_event_id = hypothesis.source_event_id
 AND channel.target_event_id = hypothesis.target_event_id
ON CONFLICT DO NOTHING;
