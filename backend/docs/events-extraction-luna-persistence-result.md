# Luna event extraction and PostgreSQL persistence results

On 2026-10-17, the test ran `openai/gpt-5.6-luna` on exactly five articles
from the local `chainnews` PostgreSQL database. Flyway applied migrations V2
and V3 successfully. All five responses passed JSON Schema and application
validation. PostgreSQL recorded five extraction runs and five event mentions.

## Stored results

| Article ID | Extraction run ID | Mentions | Events |
|---|---|---:|---|
| `7add8649-d0e4-4226-9557-9250fb3ccd78` | `64ee80b0-3a9e-4755-b87c-8fb26a1ebedc` | 3 | release occurred, weights release planned, funding occurred |
| `ca2eeccf-adb9-4019-8ad8-6de73c6efe28` | `41f65c45-2655-4f2c-8e6d-aaf561d27ef8` | 1 | financial results occurred |
| `0112b736-fbca-4c9a-a460-e556e598f45b` | `f4fca54b-7c1b-404c-8964-4166793b3cab` | 0 | valid empty result |
| `ed92c591-b673-4088-9553-de38dacd1606` | `4332d95a-2866-4fd3-b542-eede1ae314d1` | 0 | valid empty result |
| `9d38826a-af69-4b79-9df5-7d7dda779fae` | `8c2ae05b-1430-4089-9037-782028535cb4` | 1 | funding occurred |

The application stores an empty extraction result to confirm that it
successfully processed the article snapshot and found no events. A model
failure has a separate status.

## JSON artifacts

The following paths refer to local output from the original run.

- Manifest — `../build/reports/day-15-gpt-5.6-luna-db-persistence-5/manifest.json`
- Mistral Large 4 — `../build/reports/day-15-gpt-5.6-luna-db-persistence-5/7add8649-d0e4-4226-9557-9250fb3ccd78.json`
- OpenAI revenue — `../build/reports/day-15-gpt-5.6-luna-db-persistence-5/ca2eeccf-adb9-4019-8ad8-6de73c6efe28.json`
- Anthropic title/content mismatch — `../build/reports/day-15-gpt-5.6-luna-db-persistence-5/0112b736-fbca-4c9a-a460-e556e598f45b.json`
- .si domain article — `../build/reports/day-15-gpt-5.6-luna-db-persistence-5/ed92c591-b673-4088-9553-de38dacd1606.json`
- Research award — `../build/reports/day-15-gpt-5.6-luna-db-persistence-5/9d38826a-af69-4b79-9df5-7d7dda779fae.json`

Each article artifact includes the source metadata, exact user prompt,
segments, raw model response, validated `ExtractionResult`, and matching
extraction run ID from PostgreSQL.

## PostgreSQL verification

```sql
SELECT r.id,
       r.article_id,
       r.model,
       r.mention_count,
       jsonb_array_length(r.result -> 'mentions') AS json_mentions
FROM event_extraction_runs r
WHERE r.model = 'openai/gpt-5.6-luna'
ORDER BY r.created_at;
```

```sql
SELECT r.article_id,
       m.mention_index,
       m.event_type,
       m.modality,
       m.statement
FROM event_mentions m
JOIN event_extraction_runs r ON r.id = m.extraction_run_id
WHERE r.model = 'openai/gpt-5.6-luna'
ORDER BY r.created_at, m.mention_index;
```

For every run, `mention_count` matched both the length of the JSONB array
`result.mentions` and the number of rows in `event_mentions`.
