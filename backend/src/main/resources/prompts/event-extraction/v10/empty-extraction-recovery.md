The preceding extraction pass returned no event mentions. Re-read every supplied segment once.

Return every event that the article explicitly states, including first-seen events with unknown time, incomplete
participants, or a type whose details are uncertain. Keep unknown fields unknown and keep incomplete arguments
incomplete; do not discard an otherwise supported event for missing information. Do not infer an event from topic,
background knowledge, or mere entity co-occurrence. Return an empty mentions array only when no segment explicitly
supports any event in the provided ontology. Follow the same JSON response contract exactly.
