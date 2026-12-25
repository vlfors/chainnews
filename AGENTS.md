# Project
- Java 25, Spring Boot 4, Spring Modulith.
- Treat this repository as one project. Use this root AGENTS.md for all Codex tasks.

# Architecture
- Follow hexagonal architecture and existing module boundaries.
- Domain must not depend on Spring or adapters.
- Application layer must not depend on adapters.
- PostgreSQL is the source of truth.
- Neo4j is a rebuildable projection.
- Respect Spring Modulith boundaries and public contracts.

# Multi-Model LLM Routing
- Treat model roles and provider routes as separate concepts. Luna, Terra, and Sol are causal-review roles; Groq, Cloudflare Workers AI, and OpenRouter are transport providers.
- Keep Terra independent from Luna. Only Terra uses the ordered provider failover chain: Groq -> Cloudflare Workers AI -> OpenRouter.
- Luna and Sol continue through the shared OpenRouter `ChatModel`. Never route Luna or Sol through the Terra failover chain unless the user explicitly changes this policy.
- Use `CHAINNEWS_CAUSALITY_STANDARD_MODEL`, `CHAINNEWS_CAUSALITY_TERRA_MODEL`, and `CHAINNEWS_CAUSALITY_SOL_MODEL` for the logical role models. Do not hard-code role selection in application code.
- Configure Terra providers with `CHAINNEWS_GROQ_API_KEY`, `CHAINNEWS_CF_ACCOUNT_ID`, `CHAINNEWS_CF_API_TOKEN`, and `CHAINNEWS_OPENROUTER_API_KEY`. Cloudflare is enabled only when both its account ID and token are present. Missing optional credentials skip that direct route; OpenRouter remains the final route.
- Keep provider-specific model IDs configurable through `CHAINNEWS_TERRA_GROQ_MODEL`, `CHAINNEWS_TERRA_CF_MODEL`, and `CHAINNEWS_TERRA_OPENROUTER_MODEL`. Do not silently add Gemini or another provider/model to the chain.
- Fail over only for transient provider failures: timeouts, connection/I/O failures, HTTP 429, HTTP 5xx, or Spring AI transient exceptions. Fail fast on authentication, authorization, malformed request, schema, and other permanent HTTP 4xx failures.
- If every route is unavailable, preserve the existing retry and `TECHNICAL_BLOCKED` audit flow. Provider exhaustion must never be converted into a causal `ACCEPT` or `REJECT` verdict.
- Keep each direct provider at zero internal retries so one exhausted provider does not delay the next route. Retry/backoff across review attempts remains owned by the causality application workflow.
- Preserve the requested Terra role model as the routing selector, then rewrite only the outbound provider model ID. Non-Terra prompts must pass through the shared model unchanged.
- Keep API keys out of source, logs, test output, reports, and commits. Agents may verify that a variable is present, but must never print or expose its value. Do not modify a user's `.env` unless explicitly requested; update `.env.example` for documented configuration changes.
- Provider routing is active only with the `openrouter` profile and outside the `local` profile. Keep synthetic and unit tests network-free with scripted or recording `ChatModel` implementations unless a live-provider test is explicitly requested.
- When changing the chain, update configuration properties, `application-openrouter.yaml`, `.env.example`, and focused routing tests together. Test route order, model rewriting, skipped unconfigured providers, transient failover, permanent-failure stop, final-route failure, and non-Terra pass-through.
- Before changing a provider endpoint or model ID, verify it against that provider's current official documentation. Do not infer production availability or quota from a development/free-tier route.

# Development
- Prefer minimal, focused changes and reuse existing components.
- Do not introduce dependencies unless necessary.
- Do not refactor unrelated code or redesign architecture without a specific reason.
- Preserve existing behavior unless the task explicitly requires changing it.
- Inspect existing files and directories before creating new ones.
- Reuse the existing project structure; ask before introducing new directories.

# Context Efficiency
- Do not scan or summarize the entire repository by default.
- Begin with the requested module, relevant entry points, and targeted symbol/file searches.
- Inspect other modules only when needed to understand dependencies and contracts.
- Do not read generated files, build outputs, large logs, or unrelated documentation unless necessary.
- Keep command output concise; avoid repeatedly reading unchanged files.
- If critical context is missing, identify the exact missing file or contract instead of exploring blindly.

# Task Workflow
- Work on one clearly defined task at a time.
- For complex tasks, produce a brief plan before editing code.
- Keep edits within the task scope; ask before making unrelated or broad cross-module changes.
- If a task requires a cross-module change, inspect and update the affected contracts and focused tests.
- Stop after completing the requested task; do not automatically start the next one.
- If blocked, report the blocker and what was attempted; do not repeat a failing approach indefinitely.

# Release Plan
- For release-preparation work, use `RELEASE_PLAN.md` in the repository root as the single shared plan.
- Read it only when the task concerns release planning or a task tracked there.
- If release planning is requested and the file does not exist, create it once in the root.
- Do not overwrite or recreate an existing plan from scratch; preserve completed work and decisions.
- Keep each item concise: ID, priority, scope, acceptance criteria, and status.
- Update the relevant item after completing release work; record blockers and important contract decisions briefly.
- Do not create additional planning files, reports, or folders unless explicitly requested.
- Do not rerun a full release audit for each task; audit again only when requested or when material changes invalidate the plan.

# Testing
- Add focused tests for changed behavior.
- Run the smallest relevant test set first.
- Avoid full integration or end-to-end test suites unless required by the change or explicitly requested.
- Run paid ChainNews E2E tests only against persistent PostgreSQL at `jdbc:postgresql://127.0.0.1:5432/chainnews`. Use the persistent Kafka and Neo4j stack for these runs. Testcontainers are for free tests only.
- For paid E2E tests, enforce the agreed per-run USD cap and keep the queue and budget ledger across restarts. Use `STOPPED` for a resumable pause. Preserve existing data unless the user explicitly authorizes a reset.
- For release verification, check cross-module contracts, integration, failure handling, and deployment separately.
- If tests cannot run, state why; never claim unexecuted tests passed.

# Output
- Keep responses concise.
- Report changed files, test commands/results, and blockers.
- For release-plan tasks, include the updated task ID and status.
- Avoid verbose explanations and extra reports unless requested.


# Workspace and File Management:
The repository root is the working directory. Use RELEASE_PLAN.md in the repository root as the single release plan. Never create new directories for plans or reports, never search the repo for alternative planning files, and never create duplicate plans. If the plan is missing, stop and report.
