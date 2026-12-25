# Event extraction responsibilities

## Responsibility

Event extraction transforms one immutable article into zero or more validated,
source-bound event mentions. The external extractor first proposes untrusted
drafts. A mention describes what the source article claims; it is not a verified
real-world fact or a canonical event.

## Invariants

- An empty extraction result is valid and differs from an extraction failure.
- Every mention belongs to exactly one article.
- Every mention contains evidence from that article.
- Every mention records how the article presents the event: `OCCURRED`,
  `ONGOING`, `PLANNED`, `POSSIBLE`, or `DENIED`.
- A trigger is optional; evidence is mandatory.
- Missing event time is represented explicitly as `UNKNOWN`.
- The article publication time is not used as the event time by default.
- Extraction uses only information present in the source article.
- Extraction does not create or select canonical events.
- Extraction does not merge mentions.
- Extraction does not infer causal relationships.
- Every extraction result records its adapter, prompt and schema versions,
  together with the configured model identifier.
- Every extraction result records its segmenter version and article content
  hash so its evidence offsets can be interpreted against the correct snapshot.
- Segment and evidence offsets are zero-based UTF-16 code-unit indices into the
  original Java `String` and use the half-open interval `[startOffset, endOffset)`.

The current structured response contract is stored at
`schemas/event-extraction/v8/response.schema.json` on the application
classpath. Deprecated schemas v1–v7 remain available for historical replay.

The executable boundary is coordinated by `ExtractArticleEvents`. It uses
`ArticleSegmenter`, calls the technology-independent `EventExtractor` port and
then delegates to `EventMentionDraftConverter`. The converter validates every
draft, verifies that each segment still matches the article at its offsets, and
creates an `EventMention` with stable `EvidenceReference` values. Only those
validated mentions are returned in `ExtractionResult`.

[EventMentionProgressionPolicy](../src/main/java/dev/vlfors/chainnews/events/internal/application/extraction/EventMentionProgressionPolicy.java)
determines which mentions advance to event resolution.
[EventExtractionPromptFactory](../src/main/java/dev/vlfors/chainnews/events/internal/adapter/llm/EventExtractionPromptFactory.java)
assembles the extraction instructions.

## Outside the boundary

- entity resolution;
- event resolution;
- causal analysis;
- graph projection;
- external fact checking.

These responsibilities belong to later pipeline stages. Keeping them outside
extraction preserves source provenance and allows extraction and resolution to
evolve independently.
