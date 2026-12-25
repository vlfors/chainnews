# OpenRouter and PostgreSQL smoke test results

On 2026-10-17, the test read three of the 65 articles in the `articles` table
using a read-only connection to `jdbc:postgresql://127.0.0.1:5432/chainnews`.
The client explicitly rolled back the transaction after `SELECT`.
The baseline used `mistralai/mistral-small-3.2-24b-instruct` with OpenRouter's
`json_object` response format.

## Selected articles

| Article ID | Test case |
|---|---|
| `7add8649-d0e4-4226-9557-9250fb3ccd78` | An explicit `TECHNOLOGY_RELEASE` and an additional `FUNDING` event |
| `ca2eeccf-adb9-4019-8ad8-6de73c6efe28` | Financial events with time and evidence checks |
| `0112b736-fbca-4c9a-a460-e556e598f45b` | A launch announced in the headline with no supporting evidence in the stored article body |

Each local artifact includes the source record metadata, the exact JSON user
message sent to the model, the raw response text and JSON, and the complete
validated `ExtractionResult` for successful responses.

- Manifest — `../build/reports/day-15-openrouter/manifest.json`
- Technology release — `../build/reports/day-15-openrouter/7add8649-d0e4-4226-9557-9250fb3ccd78.json`
- Financial results — `../build/reports/day-15-openrouter/ca2eeccf-adb9-4019-8ad8-6de73c6efe28.json`
- Title/content mismatch — `../build/reports/day-15-openrouter/0112b736-fbca-4c9a-a460-e556e598f45b.json`

## Results with `json_object`

### Technology release — rejected by JSON Schema

The model returned two `TECHNOLOGY_RELEASE` mentions and one `FUNDING`
mention. The first used `WEEK` for `granularity`. Schema v1 allows only
`INSTANT`, `DAY`, `MONTH`, `YEAR`, and `UNKNOWN`. The validator rejected the
entire response and created no `EventMention` records.

### Financial results — rejected by application validation

The JSON passed schema validation. The second mention cited `P002` in
`time.segmentId` but included only `P005` in its evidence.
`EventMentionDraftConverter` stopped with the error
`time segmentId must be included in evidence` and returned no partial result.

### Title and content mismatch — verified empty result

The model returned the expected empty result. Only the headline mentioned the
event. The stored article body contained unrelated advertising.

```json
{
  "eventMentions": []
}
```

## Provider-side JSON Schema validation

A separate run supplied the full v1 schema with `response_format=json_schema`.
All three calls ended before the client received model content. The
OpenAI-compatible client reported `choices is not set` because the response
lacked the `choices` field.

The second run wrote its diagnostic manifest to
`../build/reports/day-15-openrouter-json-schema/manifest.json`.
The runtime switched back to `json_object` and retained local JSON Schema
validation as the authoritative check.

## Findings

The test verified PostgreSQL connectivity, OpenRouter authentication, the
endpoint, and model access. The baseline model failed the extraction contract
on two of the three articles. Both responses were correctly rejected.

The baseline tested the read-only `Article -> EventMention` flow and made no
database writes. A [follow-up run](events-extraction-luna-persistence-result.md)
verified persistence.

## Repeat benchmark and default model selection

Each model received the same system and user prompts and the same three
articles from PostgreSQL at `temperature=0`. A response counted as valid
only after passing both the local JSON Schema and application checks.

| Model | Runs | Valid responses | Outcome |
|---|---:|---:|---|
| `mistralai/mistral-small-3.2-24b-instruct` | 1 | 1/3 | Inconsistent baseline results |
| `openai/gpt-4o-mini` | 1 | 2/3 | Evidence did not match the source verbatim |
| `openai/gpt-4.1-mini` | 2 | 5/6 | The second run violated the `UNKNOWN` time rule |
| `openai/gpt-5.6-luna` | 3 | 9/9 | Selected as the default at the time |

All three `gpt-5.6-luna` runs produced the same event counts and types.
The first article yielded a completed `TECHNOLOGY_RELEASE`, a planned
release of model weights, and a `FUNDING` event. The second yielded one
`FINANCIAL_RESULTS` event. The third yielded no events. Only the wording
of `statement` varied slightly, as the contract allowed.

The original benchmark wrote these local manifests.

- gpt-4o-mini, pass 1 — `../build/reports/day-15-model-benchmark/gpt-4o-mini-pass-1/manifest.json`
- gpt-4.1-mini, pass 1 — `../build/reports/day-15-model-benchmark/gpt-4.1-mini-pass-1/manifest.json`
- gpt-4.1-mini, pass 2 — `../build/reports/day-15-model-benchmark/gpt-4.1-mini-pass-2/manifest.json`
- gpt-5.6-luna, pass 1 — `../build/reports/day-15-model-benchmark/gpt-5.6-luna-pass-1/manifest.json`
- gpt-5.6-luna, pass 2 — `../build/reports/day-15-model-benchmark/gpt-5.6-luna-pass-2/manifest.json`
- gpt-5.6-luna, pass 3 — `../build/reports/day-15-model-benchmark/gpt-5.6-luna-pass-3/manifest.json`

Nine responses provide limited evidence of production quality. Broader
evaluation requires a larger gold dataset and separate measurements of
schema pass rate, event precision and recall, and consistency across runs.
