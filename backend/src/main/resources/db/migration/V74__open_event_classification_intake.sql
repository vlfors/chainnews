-- REL-119: extraction retention precedes a semantic classification decision.
-- UNCLASSIFIED means no classifier decision exists yet; UNMAPPED and DISPUTED
-- remain terminal semantic outcomes with no canonical event type.

ALTER TABLE event_mentions
    DROP CONSTRAINT event_mentions_classification_state;

ALTER TABLE event_mentions
    ADD CONSTRAINT event_mentions_classification_state CHECK (
        (classification_state = 'MAPPED' AND event_type IS NOT NULL)
        OR (classification_state IN ('UNCLASSIFIED', 'UNMAPPED', 'DISPUTED')
            AND event_type IS NULL)
    );

ALTER TABLE event_mention_classification_versions
    DROP CONSTRAINT event_mention_classification_state;

ALTER TABLE event_mention_classification_versions
    ADD CONSTRAINT event_mention_classification_state CHECK (
        (state = 'MAPPED' AND mapped_event_type IS NOT NULL)
        OR (state IN ('UNCLASSIFIED', 'UNMAPPED', 'DISPUTED')
            AND mapped_event_type IS NULL)
    );

CREATE OR REPLACE FUNCTION prepare_event_mention_evidence_v3() RETURNS TRIGGER AS $$
BEGIN
    IF NEW.raw_type_label IS NULL THEN
        NEW.raw_type_label := NEW.event_type;
    END IF;
    IF NEW.mention_key IS NULL THEN
        NEW.mention_key := md5(NEW.extraction_run_id::text || '|' || NEW.mention_index::text || '|'
            || NEW.statement || '|' || NEW.evidence::text)
            || md5(NEW.evidence::text || '|' || NEW.statement);
    END IF;
    IF NEW.classification_state IS NULL THEN
        NEW.classification_state := CASE
            WHEN NEW.event_type IS NULL THEN 'UNCLASSIFIED'
            ELSE 'MAPPED'
        END;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
