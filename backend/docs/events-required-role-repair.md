# Repairing missing roles during event extraction

Stage 0 acceptance covered this workflow and its regression tests. See the
[extraction boundary](events-extraction-boundary.md) for the responsibilities
of the extractor and [OpenAPI](query-openapi.yaml) for manual HTTP ingestion.

## Required-role repair

After the first extraction response is validated, `ExtractArticleEvents` checks
every mention with `RequiredIdentityRoleCompletenessChecker` against
`EventTypeResolutionPolicy` (`allOf`, `anyOf`, distinct-value cardinality).
If any mention is incomplete, the extractor is called **once per article**
(`EventExtractor.repairRequiredRoles`) with only the missing roles.

`RequiredRolePatchMerger` accepts a patch only if the mention and role were
requested, the role is allowed for the type, and the quote occurs verbatim and
exactly once in the referenced segment and contains the value. The patched
mention must pass the existing converter. A patch can only add arguments (and
their evidence segment); an invalid patch is rejected whole and the original
mention is kept.

Diagnostics are stored in `event_extraction_runs.result -> 'requiredRoleRepair'`:
status `NOT_REQUIRED | APPLIED | NO_EVIDENCE | INVALID_RESPONSE | PROVIDER_FAILED`,
provider call count, accepted/rejected patches, per-mention requested and
remaining gaps. Provider failures record only the exception type.

Versions: `spring-ai-event-extractor-v2`; prompt and schema versions are
composites (`event-extraction-prompt-v2+required-role-repair-prompt-v1`,
`event-extraction-response-v2+required-role-repair-response-v1`), so changing
the repair prompt or schema creates a new extraction run.

## Lifecycle check

`CandidateEventVerifier` (`candidate-event-verifier-v2`) adds a `LIFECYCLE`
check: a mention may attach only to an Event whose lifecycle is not more
advanced (`PLANNED` cannot join `ONGOING/OCCURRED`, `ONGOING` cannot join
`OCCURRED`). The verifier version is part of the resolution processing
fingerprint. Stored source facts without `lifecycle` are read using the
mention modality.

## Re-extraction

Disabled by default:

```text
CHAINNEWS_EVENT_EXTRACTION_REPROCESSING_ENABLED=false
CHAINNEWS_EVENT_EXTRACTION_REPROCESSING_BATCH_SIZE=25
CHAINNEWS_EVENT_EXTRACTION_REPROCESSING_POLL_INTERVAL=1m
CHAINNEWS_EVENT_EXTRACTION_REPROCESSING_INITIAL_DELAY=30s
CHAINNEWS_EVENT_EXTRACTION_REPROCESSING_TOPIC=article.reextraction-requested.v1
```

`JdbcArticleReextractionScanner` selects the latest run of each article where a
mention's latest resolution decision is `MISSING_REQUIRED_IDENTITIES` and no run
exists for the current extraction fingerprint. It writes one outbox job per
`(article, fingerprint)`; the event type embeds the fingerprint, so the existing
outbox unique key prevents duplicates.

`ArticleReextractionKafkaConsumer` claims the job in `consumer_inbox` and calls
`ExtractPersistedArticleEvents.reextract`. The article processing state and the
old run stay unchanged; `event_extraction_run_supersessions` links old and new
runs, and new mentions get resolution jobs as usual. Exhausted retries go to
`<topic>.DLT` with header `chainnews-failure-stage: EXTRACTION_REPROCESSING`.

The resolution reprocessor skips mentions of superseded runs.

## Procedure

1. Enable extraction reprocessing and wait until no `ARTICLE_EXTRACTION` jobs are
   pending; disable it.
2. Enable resolution reprocessing and wait until no resolution jobs are pending;
   disable it.
3. Run both scanners again and verify they queue nothing.

## Invalid mentions and failed articles

A draft that fails the trust boundary (for example, an argument or trigger
that does not occur verbatim in its segment) is rejected on its own. Valid
mentions of the same article are stored, and the rejected draft is recorded
in `event_extraction_runs.result -> 'rejectedMentions'` as
`{draftIndex, type, reason}`. Rejected drafts are not sent to required-role
repair. Segment anchoring is still checked once per article, so a segmenter
defect fails the article instead of turning into rejections.

When a `news.received` record is dead-lettered (non-retryable error or
exhausted retries), the recoverer publishes it to the DLT first and then sets
`articles.processing_state = 'FAILED'`. A `COMPLETED` article is never moved
back.
