-- Active Event relations form a directed acyclic graph. PostgreSQL is authoritative; Neo4j only projects it.
CREATE OR REPLACE FUNCTION event_relations_reject_graph_cycle() RETURNS trigger AS $$
DECLARE
    closes_cycle BOOLEAN;
BEGIN
    IF NEW.status <> 'ACTIVE' THEN
        RETURN NEW;
    END IF;
    IF TG_OP = 'UPDATE' AND OLD.status = 'ACTIVE'
       AND OLD.source_event_id = NEW.source_event_id AND OLD.target_event_id = NEW.target_event_id THEN
        RETURN NEW;
    END IF;

    -- Serialize topology additions so concurrent A -> B and B -> A writes cannot both inspect an old snapshot.
    PERFORM pg_advisory_xact_lock(hashtextextended('chainnews:causal-graph-activation', 0));
    WITH RECURSIVE reachable(event_id) AS (
        SELECT target_event_id
        FROM event_relations
        WHERE status = 'ACTIVE' AND source_event_id = NEW.target_event_id
        UNION
        SELECT relation.target_event_id
        FROM event_relations relation
        JOIN reachable path ON relation.source_event_id = path.event_id
        WHERE relation.status = 'ACTIVE'
    )
    SELECT EXISTS (
        SELECT 1 FROM reachable WHERE event_id = NEW.source_event_id
    ) INTO closes_cycle;

    IF closes_cycle THEN
        RAISE EXCEPTION 'active causal relation would create a graph cycle: % -> %',
            NEW.source_event_id, NEW.target_event_id
            USING ERRCODE = '23514', CONSTRAINT = 'event_relations_acyclic';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER event_relations_acyclic_guard
    BEFORE INSERT OR UPDATE ON event_relations
    FOR EACH ROW EXECUTE FUNCTION event_relations_reject_graph_cycle();
