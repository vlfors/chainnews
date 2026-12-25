# Language model budgets and cost controls per run

Status: implemented and verified offline for optional `REL-91` on 2026-11-29.
This document does not authorize a paid run, does not enable production causal
edges and is not a prerequisite for the closed-corpus technical admission in
`REL-92`. The provider reconciliation path is implemented, but no real-provider
smoke was authorized or executed as part of REL-91.

## 1. Problem and boundary of the guarantee

ChainNews cannot promise an exact real-time USD hard cap from token accounting
alone:

- provider/model prices can change;
- a routed model may be served by a different provider route;
- the final bill can contain rounding, cached-token rules or provider-specific
  adjustments unknown before the response;
- completed-call usage is known only after a paid request;
- several workers can have requests in flight concurrently;
- an OpenRouter account balance delta can include unrelated traffic when the
  API key is shared;
- the account endpoint can be delayed or unavailable.

Therefore the system exposes three separate controls and never presents one as
another:

1. **Hard technical limits** — article, call, token, concurrency and time
   quotas. These are enforced locally and do not depend on a USD price.
2. **Estimated USD guard** — persisted usage multiplied by a price snapshot
   frozen before the run. It stops new work only when every admitted route has
   a known price.
3. **Provider reconciliation** — comparison with the provider-reported cost or
   account delta after the run. It verifies the estimate; it is not the primary
   admission mechanism.

The only strict financial guarantee available before dispatch is a bound on
the number and maximum token size of paid calls. Exact USD cost becomes
verified only after provider reconciliation.

## 2. Safety invariants

The implementation must preserve all of the following:

1. Missing price, token usage or provider reconciliation is never converted to
   zero cost.
2. A paid request cannot start without an atomic call/token reservation for its
   run, stage, work identity and attempt.
3. Re-delivery or replay of the same attempt reuses its ledger entry and cannot
   reserve or pay twice.
4. Schema repair is a separate paid attempt with its own quota and ledger row.
5. Emergency stop prevents new provider dispatch but does not delete queued
   work, decisions, audit data or completed usage.
6. PostgreSQL is the source of truth for reservations, attempts and saved
   usage. In-memory counters are metrics only.
7. Provider balance is used only for reconciliation. It cannot make a locally
   unaccounted call disappear.
8. A reservation with an uncertain provider outcome fails closed: it remains
   charged against the technical quota until reconciled or explicitly resolved
   by an audited operator action.
9. Scripted/local providers use `NOT_APPLICABLE_SCRIPTED` and consume no paid
   quota.
10. Production-edge enablement is independent of budgeting. Shadow remains the
    default and a budget pass cannot activate an edge.

## 3. Run manifest and price snapshot

Before the first paid dispatch the run manifest must be immutable and contain:

- run ID, commit and configuration generation;
- dataset/source identity and maximum article count;
- exact logical stage: extraction, embedding, Luna analysis, Terra review, Sol
  review or schema repair;
- requested model ID and, when routing can be fixed, provider/route ID;
- currency;
- input, cached-input and output price per million tokens;
- source and observation time of the price;
- maximum calls per stage;
- maximum total input/output tokens per stage;
- maximum output tokens per request;
- maximum concurrent paid calls per stage and for the whole run;
- processing deadline and emergency-stop state;
- estimated USD alert and stop thresholds, if all routes have known prices;
- provider reconciliation key fingerprint, never the API key itself.

Prices are a historical snapshot for this run. A later price update must not
rewrite an old report. If a route can change dynamically and no conservative
maximum price is known, its USD status is `COST_UNVERIFIED`; only the hard
call/token limits may admit it.

For a run that claims provider reconciliation, use a dedicated API key that is
not shared with another process during the measurement window. Without an
exclusive key, account-delta reconciliation is `COST_UNVERIFIED` unless the
provider supplies authoritative per-request cost identifiers.

## 4. Hard limits independent of price

Every paid run must define the following hard limits even when USD prices are
known:

| Limit | Purpose |
|---|---|
| Maximum accepted articles | Prevent an RSS source from expanding the run indefinitely |
| Calls per stage | Bound extraction, embedding, Luna, Terra, Sol and repair fan-out separately |
| Repair calls | Prevent malformed output from creating an open retry loop |
| Input tokens per stage | Bound repeated large dossiers and article prompts |
| Output tokens per stage | Bound verbose or malformed model responses |
| Output tokens per request | Provide a conservative reservation before dispatch |
| Total paid concurrency | Bound unknown in-flight exposure |
| Per-stage concurrency | Prevent one stage from consuming the whole run |
| Work deadline | Stop admission of new paid work after the declared window |
| Provider retry attempts | Bound transient network/provider retries |

The admission decision is atomic. A request is admitted only if reserving its
call slot and conservative token maxima keeps every hard limit within the run
manifest. A request rejected by a hard limit remains recoverable with a named
terminal/pause reason; it is not silently dropped.

Token reservation should use the actual prepared prompt token estimate plus a
bounded safety margin and the configured maximum output tokens. If reliable
tokenization is unavailable, use the declared per-request maximum rather than
an optimistic average.

For causal-pair work, admitting a new Luna analysis also reserves the normal
completion cycle: one Terra review and one possible Sol conflict review. A new
weak pair must not consume the last call slots needed to finish a stronger pair
already started. The reserve is released as soon as the workflow proves a tier
unnecessary: all of it when no review is queued, or only the unused Sol slot
when Terra closes without conflict. Retries and schema repairs remain separate
bounded attempts and never masquerade as unused completion reserve. The run
report records outstanding reserved review calls. A terminal analysis failure
or exhausted schema redrive releases its pair's reserve because no review can
be produced. Outstanding reserve is counted as unfinished activity by the live
drain fence, so a leak cannot be reported as `IDLE`.

Paid ordering is pair-local and evidence-first: exact canonically bound claims,
fully grounded paths, partial paths, then search hypotheses. Different classes
are never packed into one analysis chunk, and a restored mixed chunk is ranked
by its weakest pair. Multiple homogeneous chunks for one target may share one
provider request and one deduplicated catalog when the combined hard limits
allow it; capacity admission remains independent per chunk, so this coalescing
does not transfer priority or reserve between classes. Claim planning reads
four ordinary planning windows before sorting, so a newer grounded pair is not
hidden by only the oldest window.
Age and target fairness break ties only inside one priority; they cannot promote
weak evidence over a grounded class. Deferred weak work remains recoverable and
does not consume a paid call until stronger admitted work has drained.

## 5. Ledger lifecycle

Each paid attempt has a stable identity:

```text
(run_id, stage, work_id, semantic_attempt, provider_attempt)
```

Recommended states:

```text
RESERVED → DISPATCHED → SETTLED
                     ↘ OUTCOME_UNKNOWN
RESERVED → CANCELLED_BEFORE_DISPATCH
```

Required fields include:

- requested model and resolved route when known;
- reservation time and lease/owner;
- reserved input/output tokens;
- actual input/cached/output usage;
- locally estimated USD and price-snapshot ID;
- provider request/generation ID when available;
- retry/repair/reuse relationship;
- final state and bounded error category;
- timestamps for dispatch and settlement.

State rules:

- `CANCELLED_BEFORE_DISPATCH` releases the reservation because no provider call
  was made.
- A crash after `DISPATCHED` cannot automatically release the reservation: the
  provider might have processed and charged it. It becomes `OUTCOME_UNKNOWN`
  until provider/request reconciliation or an explicit audited resolution.
- A retry receives a new provider attempt and consumes its own call quota.
- Semantic reuse references an existing settled row and consumes no new quota.
- Repair references the original attempt but remains a separate paid row.

### Bounded network failure recovery

The transport timeout is not the worker's only deadline. Causal analysis has an
outer 90-second wall-clock deadline and model review has an outer four-minute
deadline (long enough for Terra's ordered provider failover). Both deadlines
must remain shorter than the work lease. A transport that ignores its own
timeout is interrupted by the outer guard, its late result is discarded and
the causality scheduler is released to process other work.

A bounded timeout is recorded as a dispatched provider attempt, never as a
free cancellation. If the configured retry policy permits another attempt, it
uses a new call reservation and exponential backoff. With the default limit of
three total attempts, analysis waits 10 seconds before the second call and 20
seconds before the third; a larger explicit limit continues with 40, 80, ...
seconds. Reviews analogously wait 1 and 2 minutes, then 4, 8, ... minutes when
more attempts are configured, with a one-hour maximum. A successful call has
no artificial delay. A process crash with no
recorded outcome remains `OUTCOME_UNKNOWN` and is not silently converted into
this retry path. Provider reconciliation must include any late charge from a
locally timed-out attempt.

### Host sleep inhibition

A paid live run must acquire an operating-system sleep inhibitor before its
first provider request. Linux blocks both `sleep` and `idle` through
`systemd-inhibit` and, on KDE/Wayland, periodically resets the native
`org.freedesktop.ScreenSaver` idle clock through D-Bus so display blanking is
also prevented. macOS uses `caffeinate`; Windows keeps system and display
availability through `SetThreadExecutionState`. Failure to acquire the
inhibitor aborts the run before paid dispatch. Scripted and unit tests do not
need this host-level capability. The report distinguishes sleep and display
protection; blocking system sleep alone must not be reported as display
protection.

The inhibitor follows the benchmark JVM. Normal completion, assertion failure
and test cancellation release it in teardown; an abruptly terminated JVM is
detected by the child monitor and releases the Linux/macOS inhibitor without
leaving a permanent lock. The live report records the mechanism and whether it
was active. This protects execution continuity only and does not alter any
quality, retry, time or spending threshold.

## 6. USD estimation and admission

For a settled call with a complete snapshot:

```text
estimatedUsd =
    inputTokens       × inputPricePerMillion       / 1_000_000
  + cachedInputTokens × cachedInputPricePerMillion / 1_000_000
  + outputTokens      × outputPricePerMillion      / 1_000_000
```

Before dispatch, `reservedEstimatedUsd` uses reserved token maxima and the
same frozen prices. USD-based admission is allowed only when all involved
prices are present and the route is bounded by that snapshot.

If any price is missing or routing is unbounded:

- do not calculate zero;
- mark the route and run `COST_UNVERIFIED`;
- disable the USD hard-stop claim;
- continue only under explicit owner approval and hard call/token limits.

The USD guard is therefore a conservative operational stop, not an invoice
guarantee. Hard technical quotas remain authoritative even when the USD guard
is active.

For a live provider run, dispatch also keeps a frozen safety reserve:

```text
dispatchStopUsd = maxUsd - usdSafetyReserve
```

No new paid request may start once observed provider spend reaches this
boundary. The default diagnostic reserve is `$0.02`; both values and the
effective boundary are recorded in the manifest and final report. The reserve
absorbs delayed balance updates and already in-flight calls. It is not extra
authorization and cannot be reused as available budget. A reserve must be
finite, non-negative and strictly smaller than `maxUsd`.

### Account-usage endpoint outage

The provider account-usage endpoint is a free reconciliation signal, not a
paid model stage and not a single point of failure. One failed read never stops
an expensive run. The live runner makes five bounded attempts by default, with
increasing waits of 1, 2, 4 and 8 seconds. Each attempt has its own five-second
HTTP deadline, so a fully unavailable check consumes at most 40 seconds before
fallback. During safe local fallback the runner does not repeat that delay
before every paid call: it probes recovery at most once per minute and forces a
final reconciliation attempt when the run finishes. HTTP status, failure
class, duration and recovery/fallback mode are recorded without response bodies
or credentials.

If every attempt fails, dispatch may continue under the existing call, input-
token, output-token and wall-clock fences only when all physical routes have
frozen prices and this conservative bound fits the USD dispatch stop:

```text
configuredTokenCeilingUsd =
    maxInputTokens  × max(inputPrice, cachedInputPrice) / 1_000_000
  + maxOutputTokens × max(outputPrice)                 / 1_000_000
```

This fallback cannot widen any ceiling and does not turn an unavailable
provider balance into zero spend. If the bound is missing or exceeds
`dispatchStopUsd`, sustained usage-endpoint failure remains a technical stop.
If any paid response omits either required token count, the local bound is no
longer auditable: that response is preserved, but the dispatch fence closes
before another paid call with `PROVIDER_TOKEN_USAGE_UNAVAILABLE`.
As with the ordinary token fence, one already dispatched request can report a
small overage; the USD safety reserve remains responsible for that in-flight
margin. The final report records whether the provider counter recovered, local
fallback was used, and whether provider reconciliation is unavailable.

## 7. Provider reconciliation and cost statuses

At the end of the run, compare the local ledger with an authoritative
per-request provider cost when available. Otherwise compare the account balance
before/after only when the API key was exclusive for the full run window.

The report uses these statuses:

| Status | Meaning |
|---|---|
| `VERIFIED` | Complete local usage/prices and provider value agree within the configured absolute/relative tolerance |
| `ESTIMATED_PROVIDER_UNAVAILABLE` | Complete local usage/prices exist, but provider reconciliation is unavailable |
| `COST_UNVERIFIED` | A price, usage record, route identity or exclusive reconciliation boundary is missing |
| `PROVIDER_MISMATCH` | Local estimate and provider value differ beyond tolerance |
| `NOT_APPLICABLE_SCRIPTED` | No paid provider was used |

The report must show both the absolute discrepancy and percentage discrepancy.
Tolerance is configuration recorded in the manifest; it must not be widened
after observing the result. Currency conversion, tax and credits must be
reported separately or cause `COST_UNVERIFIED` when they cannot be normalized.

## 8. Emergency stop

The emergency stop is a persisted run state, not only an environment variable
read at startup. When enabled:

- workers finish persistence for already completed provider responses;
- no new paid request or repair is dispatched;
- queued work remains visible and recoverable;
- `results.json` records who/what triggered the stop, time and final backlog;
- restart does not resume paid work until an explicit audited redrive/resume
  action creates a new admission decision.

Automatic triggers may include hard call/token exhaustion, estimated USD stop,
work deadline, provider mismatch discovered during incremental reconciliation
or operator action.

## 9. Verification strategy

Most of REL-91 must be verified without a paid provider.

### Unit tests

- input/output/cached-token arithmetic and rounding;
- missing price or usage never becomes zero;
- unknown route disables the USD guarantee;
- hard limits reject the next reservation at the boundary;
- the USD safety reserve closes new dispatch at `maxUsd - reserve`, and invalid
  reserve configurations fail before provider access;
- repair and retry consume separate quotas; reuse does not;
- all cost-status transitions.

### PostgreSQL persistence tests

- several workers compete for the final call/token reservation and only the
  allowed number succeeds;
- duplicate delivery returns the existing ledger row;
- crash before dispatch releases safely;
- crash after dispatch becomes `OUTCOME_UNKNOWN` and remains counted;
- emergency stop races with reservation without allowing a later dispatch;
- redrive preserves audit history and creates an explicit new attempt.

### Scripted end-to-end tests

- extraction → analysis → review → repair uses the expected stage quotas;
- a deliberately malformed first review consumes one repair slot;
- the run stops on hard token/call limits with a complete report;
- provider-balance failure produces `ESTIMATED_PROVIDER_UNAVAILABLE`;
- missing route price produces `COST_UNVERIFIED` and a failed cost gate;
- shadow decisions create no active PostgreSQL or Neo4j causal edge.

### Minimal paid verification

Mocks cannot prove the provider's real price. After all offline tests pass, one
explicitly approved minimal smoke with a dedicated key verifies:

- saved provider request IDs and token usage;
- frozen price snapshot;
- local estimated total;
- provider-reported total or exclusive-key balance delta;
- discrepancy and final status.

This smoke validates reconciliation only. It must not be repeated merely to
obtain a preferred cost result.

## 10. Initial profile for the 5+3-per-topic RSS smoke

The values below are a conservative starting profile, not universal product
defaults. The preflight report must estimate whether the frozen corpus can fit
before paid dispatch:

| Control | Initial ceiling |
|---|---:|
| Accepted articles | 24 total |
| Extraction attempts | 30 |
| Embedding requests | 40 |
| Luna analysis calls | 120 |
| Terra/Sol review calls | 60 combined |
| Schema-repair calls | 10 |
| Total paid concurrency | 1 |
| Work deadline | 45 minutes |
| Estimated USD alert | `$3` when all prices are known |
| Estimated USD stop | `$5` when all prices are known |

These ceilings are intentionally independent. Reaching one stops admission
even if the estimated USD value remains below `$5`. If preflight predicts that
the corpus cannot fit, the owner changes the manifest before the run; the
system must not silently raise a limit while processing.

## 11. REL-91 acceptance interpretation

REL-91 may be closed only when:

- hard article/call/token/concurrency/deadline limits are enforced atomically;
- every paid attempt, including retry and repair, is represented exactly once;
- duplicate/reused work cannot create a new charge;
- emergency stop prevents new dispatch and preserves recoverable state;
- estimated USD is based on an immutable price snapshot;
- missing price/usage/route produces `COST_UNVERIFIED`;
- provider reconciliation produces one of the explicit statuses above;
- concurrency, crash and replay cases pass offline;
- the minimal paid reconciliation smoke, if authorized, records its exact
  manifest and does not claim an exact USD hard cap beyond provider evidence.

REL-91 must not be described as guaranteeing the final provider invoice. Its
guarantee is deterministic workload containment plus auditable estimation and
post-run reconciliation.

## 12. Priority adjacent-leg path review

The implicit-path benchmark has one separately controlled paid phase after the
candidate-construction snapshot is frozen and before the ordinary paid pair
queue is opened. It does not wait for global `IDLE`, which may never occur on a
continuously running server. The phase deduplicates discovery-only adjacent
legs across all required paths and then applies:

- Luna and an independent Terra call for every unique leg;
- Sol only when Luna and Terra disagree on outcome or accepted relation type;
- the same run-wide call, input-token, output-token, USD and deadline ceilings;
- an account-usage check before every new call and mandatory provider token
  usage in every paid response;
- bounded increasing pacing between successful calls
  (`CHAINNEWS_BENCHMARK_FINAL_PATH_PACE_BASE` to
  `CHAINNEWS_BENCHMARK_FINAL_PATH_PACE_MAX`);
- no automatic retry after a timeout or unknown provider outcome.
- a dynamic call reservation of at most four calls per unfinished unique leg:
  Luna, Terra, one evidence-reference repair shared by the leg, and Sol only on
  semantic conflict; ordinary weak pairs cannot borrow this reservation, and
  every unused slot is returned after Luna/Terra agreement.

The maximum response size and hard call timeout are fixed in the run manifest.
Before dispatch, all dossiers and the immutable batch fingerprint are written
to `final-path-leg-reviews.json`. The journal then persists dispatch intent,
the raw response plus usage, and the parsed decision as separate atomic states.
`CHAINNEWS_BENCHMARK_FINAL_PATH_RESUME` resumes only unpaid work from a v3
checkpoint, can read legacy v2 checkpoints, and skips extraction, discovery and
the ordinary pair queue. Decision and evidence-repair calls have distinct kinds
and a repair records the original call ID. A
provider outcome that was dispatched but not saved is never retried
automatically. The final calls are included in frozen-price cost
reconciliation under `final-path-luna`, `final-path-terra` and, only on
conflict, `final-path-sol`.

A paid response whose semantic fields are valid but whose evidence IDs are not
in the dossier may use exactly one additional same-role repair call per leg.
The repair output contains only the original call ID and exact invalid-to-valid
ID replacements. It cannot change the original outcome, relation type, evidence
level, confidence, reason codes or rationale; Java rejects extra semantic fields,
foreign IDs, missing replacements, removed valid IDs and citation-count changes.
The raw repair response and usage are journalled before parsing, so restart
reuses them without another charge. A failed repair or another durably saved
contract violation is terminal only for that leg as unresolved with
`REVIEW_CONTRACT_FAILURE`, does not call Sol, and does not abort unrelated legs.
A dispatched outcome that was not durably saved still stops the batch
fail-closed and is never automatically retried. Missing paid usage also stops
new dispatches. Round reports preserve nullable audit fields such as
`stopReason`; report assembly must not turn a successful null value into an
exception after paid work has completed.

Accepted reviews are an audit-only overlay on the frozen graph snapshot. A
fully confirmed `A → B → C → D` does not require a separate `A → D` verdict.
Reviews do not create `A → D`, do not mutate a production causal
decision and do not activate a PostgreSQL or Neo4j edge. A partial or
technically blocked batch therefore remains visible and fails the implicit-path
quality gate without corrupting online state.

Unexpected accepted relations are emitted to
`unexpected-accepted-audit.json` under a fail-closed, no-auto-allowlist policy.
They cannot weaken a threshold or become accepted test exceptions merely
because a model returned them.

## 13. Doubled full-run ceilings after the 2026-11-27 capacity stop

The paid v6 run at
`backend/build/benchmark-live-v6-paid-20261127-final/run-20261127T064941Z/results.json`
spent `$0.05239038` on extraction and embeddings, then stopped before final-path
dispatch with `FINAL_PATH_CALL_CAPACITY`. The frozen batch contained 74 unique
legs. With 138 calls already admitted and the required four-call worst-case
reservation per leg, the admission proof required 434 call slots while the old
ceiling exposed only 350. This was a technical-capacity stop, not an exhausted
USD budget or a causal-quality result.

The default full-run ceilings are therefore doubled as one coherent envelope:
`$1.50` maximum spend with `$0.04` safety reserve, 600 unique pairs, 1200 pair
attempts, a `540/30/30` initial channel split, 700 calls, 3M input tokens, 700k
output tokens and `PT120M`. Final-path responses use at most 1600 output tokens
and `PT4M`, and alternative-path review permits at most 32 local rounds. The
effective values and the 32-round limit are frozen into manifest v10.

These larger ceilings do not weaken semantic gates, change path priority or
activate production edges. The USD fence remains independent and authoritative;
unused call, pair and token capacity cannot authorize spend beyond the frozen
`$1.50` ceiling.

## 14. Business-validation envelope superseding section 13

For the next full business-validation run, the historical local ceilings in
section 13 are no longer run-terminal. Exactly two hard resource stops remain:
2000 provider calls and `$3.00` attributable run spend. Pair counts, pair
attempts, channel shares, response sizes, per-call timeouts and local path
rounds may still act locally, but can only defer or mark their pair, leg or
stage. They cannot close the whole run.

`CausalBenchmarkRunGovernor` is the sole run-level decision policy. The atomic
dispatch fence still refuses a 2001st call, but does not classify local stage
failures as terminal. Final-path execution records a local failure on its leg,
continues unrelated legs, then reports the partial stage to the governor. The
ordinary queue still opens unless the governor sees the global call/USD stop,
unverifiable budget accounting, interruption, or loss of the paid-call journal.
The final report stores the local stage reason separately from the run stop.

Final-path review receives priority over the ordinary queue by reserving all
remaining global call capacity while its current plan is active. The
reservation is accounting priority only: consuming its initial estimate does
not close dispatch, and newly exposed alternative paths continue against the
same 2000-call counter. The review loop ends when no review batch is required
or when the same immutable batch fingerprint recurs; the latter is the cycle
guard.

The provider account-usage endpoint remains an audited budget signal but is no
longer a single-point stop. A temporary outage is retried with backoff and then
falls back to the conservative observed-run cost computed from recorded usage
and frozen maximum tariffs. Each later call rechecks that observed cost. If
neither provider usage nor complete local accounting can enforce the `$3.00`
budget, dispatch still fails closed because that is one of the two retained
limits.

The 2026-11-27 run that stopped after 396 calls exposed the defect corrected by
this contract: an initial 256-call final-path reservation was treated as an
independent ceiling although 304 global calls remained. It is not a causal
quality result. Manifest v12 records `CALLS_AND_USD_ONLY`, a 2000-call maximum,
`$3.00`, `RECORD_LOCALLY_CONTINUE_GLOBAL_FLOW`, the central decision owner and
priority-only final-path reservation.

The post-change zero-provider end-to-end run is
`backend/build/benchmark-scripted-v6/run-20261127T091345Z/results.json` (SHA-256
`d1021782f9bc81ebf41a670cd3e94d2c22e0a52a02e238efd061d1b575bc1ac8`). Both
frozen and metamorphic phases reached `IDLE` and passed: strict 10/10, completed
decisions 9/10, implicit discovery/mechanism/final decision 4/4, hard negatives
2/2, four saved mediated paths, zero active edges and zero external calls.
