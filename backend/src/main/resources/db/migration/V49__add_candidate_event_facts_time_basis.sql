-- REL-46: whether the event time is stated by the articles or only the week before the first publication.
ALTER TABLE candidate_event_facts ADD COLUMN time_basis VARCHAR(32) NOT NULL DEFAULT 'STATED'
    CONSTRAINT candidate_event_facts_time_basis CHECK (time_basis IN ('STATED', 'PUBLICATION_FALLBACK'));
