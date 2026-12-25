-- REL-60: time of the first unanalysed change of the target; a new generation of a still-waiting group keeps it,
-- so available_at = least(now + quiet period, pending_since + max wait).
ALTER TABLE causal_target_groups ADD COLUMN pending_since TIMESTAMPTZ;
UPDATE causal_target_groups SET pending_since = ready_at WHERE pending_since IS NULL;
ALTER TABLE causal_target_groups ALTER COLUMN pending_since SET NOT NULL;
