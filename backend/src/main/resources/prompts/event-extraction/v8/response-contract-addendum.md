# Semantic-proposition response contract addendum v8

This addendum replaces every earlier **Output contract** section. Where an
earlier instruction says that the root contains only `eventMentions`, or shows
an event mention without `key`, this addendum wins.

Return exactly one JSON object and nothing else. Do not wrap it in Markdown.
The root object must contain exactly these two properties:

- `eventMentions`: zero or more event mention objects;
- `relationClaims`: zero or more semantic relation-proposition objects.

When the article has no supported event, return exactly:

```json
{"eventMentions":[],"relationClaims":[]}
```

Every event mention must contain a unique `key` matching `E1`, `E2`, and so
on, in addition to the event fields defined by the base contract. Keys exist
only inside this response and allow a proposition to bind its two mentions.

Example shape (field values are illustrative, not article facts):

```json
{
  "eventMentions": [
    {
      "key": "E1",
      "type": "MARKET_MOVEMENT",
      "statement": "The asset rose",
      "modality": "OCCURRED",
      "arguments": [],
      "time": {
        "expression": null,
        "kind": "UNKNOWN",
        "granularity": "UNKNOWN",
        "start": null,
        "end": null,
        "segmentId": null
      },
      "evidence": [{"segmentId": "P001"}]
    }
  ],
  "relationClaims": []
}
```

Each `relationClaims` item follows the semantic proposition fields from the v7
addendum. `causeKey` and `effectKey` must each name exactly one emitted event
mention. Do not emit a proposition when either event was not emitted.
