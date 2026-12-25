The first extraction pass returned one or more event mentions. Re-read every supplied segment exactly once and
compare the article with `alreadyExtractedMentions`.

Return only event mentions that the article explicitly states and the first pass omitted. Include a restated cause,
background event, or effect when it is itself an event in the supplied ontology and has direct segment evidence.
Unknown time, incomplete participants, first occurrence, or uncertain classification details do not make an
otherwise supported event absent; keep unknown fields unknown. Do not repeat an already extracted mention, infer
events from topic or outside knowledge, or return relation claims in this pass. Return an empty `eventMentions`
array when the first pass was complete. Follow the same event-mention JSON contract and source-evidence rules.
