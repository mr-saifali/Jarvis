# Capability expansion — phased Marcus / Muse / open-source plan

**Status:** foundation slices and a bounded code-intelligence vertical slice implemented-local; the broader expansion remains in progress · 2026-12-18
**Decision:** deliver one subsystem at a time with automated tests and explicit live-verification gates.
**Cloud changes:** none in this checkpoint. No cloud migration, provider deployment, secret creation, paid API call, or secret-value handling occurred.

## 1. Confirmed scope and honesty rules

- Build secured equivalents of useful Arena-style capabilities: web search/fetch, image search/generation/editing, artifacts/files, voice, code/session tools, and connected apps.
- **Muse baseline remains:** `docs/MARCUS_X_PLAN.md` — perception, memory, reasoning, proactive goals, Gmail/Calendar/Spotify/Notion/Drive/WhatsApp/MCP connectors, and conversational streaming voice with barge-in.
- **Provider correction remains active:** use free/open-source models across chat, planning, routing, extraction, memory, and vision, with no silent proprietary/paid fallback. Docker is the primary sandbox direction; legacy Daytona must not be presented as satisfying that requirement without explicit clarification and evidence. Exact runtime/model IDs are not selected.
- Google connector/OAuth plans remain for the relevant Muse connectors, but a Google account or Gemini key does not prove Search, Image, Speech, or free/open-model access. Each product, scope, price, and authorization needs separate confirmation.
- **File retention remains phased:** session-lifetime guest files first, permanent private Supabase Storage second. They are different features and require different deletion/authorization tests.
- Arena's internal models, voice selections, and connected-app authorizations cannot be copied into Marcus. Each equivalent needs its own provider implementation and user authorization.
- Existing chat-first UI work and the broader checkpoint changes are preserved on this branch.
- A capability is **ready_verified** only after trusted server-side evidence and a proof reference exist. Mocked tests, SDK declarations, configuration presence, and provider health are reported separately.
- Agent/library count is not an intelligence metric. Measure task success, tool reliability, latency, tokens, cost, recovery, and security before adopting a framework.

## 2. Host and infrastructure decision

The earlier primary recommendation for a free always-on worker was Google Cloud Compute Engine `e2-micro`, subject to eligibility and quota. Official Google free-tier documentation describes one non-preemptible `e2-micro` in eligible US regions, 30 GB-months standard persistent disk, and limited outbound transfer. It requires a billing account and is **not a spending cap**; overage can be billed or consume trial credits. Budget alerts, quotas, and a user-controlled hard spending limit are required.

- Reference: https://docs.cloud.google.com/free/docs/free-cloud-features
- This is a recorded recommendation, **not a provisioned or verified host**. No credentials or infrastructure were created.
- Render Free was previously rejected for persistent PTY use because its official documentation describes idle spin-down, ephemeral files, and restarts: https://render.com/docs/free
- Oracle Cloud Always Free remains only a fallback with capacity/idle-reclamation conditions: https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm
- A local/dedicated Docker worker may be preferable for control and cost, but its hardware, socket permissions, image provenance, egress, and operations cost must be measured. Free software does not mean free hosting.

See [`COST_ANALYSIS.md`](COST_ANALYSIS.md) before selecting any host.

## 3. Current audit evidence

| Area | Verified in this checkpoint | Limit / consequence |
|---|---|---|
| Brain dependencies | Node `^22.19.0` (minimum 22.19.0, bounded to the 22.x major); no npm runtime/dev dependencies in the manifest; lockfile contains only the root package. | Existing local `node_modules` contains extraneous E2B-era packages; clean-install reproducibility is unresolved. |
| Sandbox providers | Shared conflict-aware Docker/Daytona selection, one-shot/persistent contracts, restrictive Docker options, owner validation, abort/final-frame regressions, and fake-provider tests exist. | No real Docker/Daytona daemon, isolation, egress, persistence, reconnect, or cleanup proof. Daytona public core is archived/current core private. |
| Code intelligence | Real local ripgrep 13.0.0 literal search, authenticated owner/root allowlists, `READ_CODE`, path/symlink/exclusion/output/time bounds, heuristic outlines, and static import specifiers are implemented. | Not Tree-sitter/LSP/Semgrep semantic analysis, diagnostics, or a production coding-quality benchmark. |
| Supabase project | Existing schema/memory foundations and prior read-only audit remain relevant. | No new migration/write or current health check occurred. Realtime was previously unhealthy; durable terminal state and pgvector recall/latency are unverified. |
| Current Marcus | Existing chat, device-scoped memory, validated planning/actions, native Android recognizer/TTS, public-fetch foundation, and terminal/code API contracts remain. | No real OAuth connector flow, image provider, streaming/barge-in voice, live browser automation, or physical-device verification is claimed. |
| Web access | Shared bounded public fetcher and existing DuckDuckGo Instant Answer path remain. | Instant Answer is not full web search; mocked network guards are not live internet proof. |
| Android | Provider-neutral sandbox notices and existing native source are preserved. | Android remains uncompiled/unrun here; no APK or physical-device claim is made. |

The detailed candidate/license matrix is in [`OPEN_SOURCE_ARSENAL.md`](OPEN_SOURCE_ARSENAL.md), and the install hygiene findings are in [`DEPENDENCY_AUDIT.md`](DEPENDENCY_AUDIT.md).

## 4. Delivery phases and current evidence

### Phase 0 — External and capability audit
**Complete as a read-only initial audit.** Provider capabilities, current gaps, external requirements, host constraints, licenses, and security invariants are recorded. Repository metadata is a signal, not a guarantee of maintenance or compatibility.

### Phase 1 — Provider-independent foundation
**Implemented slices exist; the whole phase remains open.**

Implemented and locally tested:
- Honest expansion matrix with separate `implemented`, `configurationRequired`, `configurationPresent`, `verified`, and `proof` fields; env values are never emitted.
- Authenticated read-only `GET /api/capabilities/expansion`; request parameters cannot mark a capability verified.
- Shared bounded public fetcher with protocol/DNS/private-address/redirect/response controls, connected to existing page reader/webhook/inspector paths.
- Shared Docker/Daytona provider selection, one-shot/persistent terminal contracts, owner scoping, confirmations, idempotency, output bounds, cleanup receipts, and fake-provider tests.
- Bounded code-intelligence module and authenticated `/api/code/*` routes with real local `rg` integration tests.
- Required arsenal, dependency, cost, and integration-status documents.

**Latest full Brain result: 213/213 passing** via `cd brain && npm test` (log `/tmp/jarvis-gemini3-full-production-final.tap`). This is local/mocked evidence only. No local Android compilation or physical-device test is claimed; the separate historical CI APK result is not a device verification. No live provider test has run. Gemini 3.8 compatibility and its preview-only limitations are recorded in `docs/GEMINI_3_8_PREVIEW.md`.

Remaining before calling Phase 1 complete: clean-install verification, remaining adapter contracts, cross-owner/replay/failure coverage on real deployment boundaries, and explicit review of unresolved proxy/network/Android risks.

### Phase 2 — Arena-style core, one vertical slice at a time
1. Full web search plus secure page fetch with citations and bounded content.
2. Image search and explicitly selected provider-backed generation/editing with content limits, private artifact storage, and honest failure receipts.
3. File/artifact upload/download with owner authorization, content limits, retention controls, and no public-by-default URLs.
4. Voice improvements: native Android path first, then explicitly selected streaming STT/TTS and barge-in only after latency/interruption tests.
5. Free/open-model routing across chat, planning, routing, extraction, memory, and vision, with measured quality and no silent paid fallback.

### Phase 3 — Persistent interactive terminal
**Recommended architecture:** an always-on Node `>=22.19.0` worker holds Docker connections; Vercel/serverless routes may authenticate and forward requests but must not be expected to preserve a live PTY connection. Legacy Daytona is optional only after separate maintenance/license/provider review.

- Named, owner-scoped sessions; server-generated session IDs; no caller-selected arbitrary sandbox ID.
- Docker container + Bash PTY, continuous approved stdin, ordered input, resize, output buffering, reconnect, and explicit kill.
- Guest files persist across commands/reconnects only for the selected retention model. Session-lifetime files and permanent cloud storage are different features.
- HTTPS output polling initially; Realtime is optional later and was previously unhealthy.
- Explicit user confirmation for session creation, input, reconnect/resize, and destruction. Model-proposed input always needs separate approval; the model never types autonomously.
- Per-owner session/rate quotas, idle/absolute expiry, bounded transcript/output, prompt-injection treatment of output as data, and cleanup receipts. Unconfirmed cleanup never reports success.
- Android review UI must show session state, exact input, output source, retention, and cleanup state without implying host access or independent effect verification.

### Phase 4 — Muse-plan connectors and conversational experience
- Gmail, Calendar, Spotify, Notion, Drive, WhatsApp Business, and explicitly allowlisted MCP servers.
- Per-connector OAuth scopes, encrypted token storage, refresh/revocation/disconnect, and per-device/user ownership. Google connector plans remain, but each provider needs its own developer app/consent and exact scopes.
- Read versus write scopes; every send/write/delete keeps explicit approval.
- Streaming STT/TTS, barge-in, multi-turn context, perception, and proactive goals remain separate acceptance tests.
- Do not install both the MCP Python SDK and FastMCP by default; choose one after fit/duplication review.

### Phase 5 — Live verification and hardening
Provider sandbox tests, real OAuth consent/revocation, Android build/device tests, PTY reconnect/input/output tests, egress tests, retention/deletion tests, load/rate tests, clean-install checks, and cleanup audits. Deployed behavior is not inferred from local mocks.

### Advanced open-source workstream — gated candidates
The latest expansion request adds sandbox alternatives (OpenSandbox, Git worktrees, Playwright, Browser Use), orchestration (Pydantic AI, LangGraph, MCP), semantic code intelligence (Tree-sitter, Serena, ast-grep, Semgrep, LSP), memory (pgvector/full-text/project memory/Mem0 only on measurable benefit), research (Context7, SearXNG, Crawl4AI, Docling), observability/evaluation, and Appium. These are **candidates, not completed integrations**. Adopt one at a time after license, compatibility, duplication, security, cost, and benchmark review; see [`OPEN_SOURCE_ARSENAL.md`](OPEN_SOURCE_ARSENAL.md).

## 5. External requirements — secrets stay in dashboards

**Do not paste secret values into chat, source, APK, logs, prompts, or guest environment variables.** Create them directly in the relevant provider dashboard and confirm only the variable name and setup completion.

| Capability | External requirement | Secure delivery / current state |
|---|---|---|
| Docker worker | Dedicated explicitly authorized host, Node 22.19+, restricted Unix socket, reviewed Bash image, resource/egress policy, HTTPS worker boundary, monitoring, budget/quota controls. | Not provisioned or live-verified. Socket is root-equivalent and never belongs in APK/browser/guest environments. |
| Legacy Daytona | Separately approved legacy API/SDK, image, dashboard-managed key, maintenance/license review, and spending/quota controls. | Optional legacy adapter only; public core archived/current core private. Not a free/OSS default and not installed here. |
| Persistent worker auth | Dedicated worker token and HTTPS URL; proposed names `JARVIS_TERMINAL_WORKER_URL` and `JARVIS_TERMINAL_WORKER_TOKEN`; reviewed proxy trust. | Contracts exist; no production worker deployment is verified. Operator/cron tokens must not authorize terminal input. |
| Terminal state | Reviewed Supabase migration for owner-scoped sessions and bounded output chunks, indexes, RLS, retention, and cleanup metadata. Proposed names: `jarvis_terminal_sessions`, `jarvis_terminal_output`. | SQL review first; execute only after explicit cloud-write approval. JSON store is development-only/process-local. |
| Permanent files | Private Supabase Storage bucket, lifecycle/retention policy, owner-prefixed objects, and download authorization. Proposed name: `JARVIS_ARTIFACT_BUCKET`. | Second file-retention phase; session-lifetime files do not satisfy permanent retention. |
| Local/open models | Exact server/runtime and model/weight IDs, licenses, hardware sizing, tool/vision evals, local API compatibility, and spending controls for any optional hosted alternative. | No model pulled/run or ID selected. No silent Ollama Cloud/proprietary/paid fallback. |
| Google full web/image search | Custom Search JSON API or another explicitly chosen product, API key, programmable search engine ID, image-search permission, quota. Proposed names: `GOOGLE_SEARCH_API_KEY`, `GOOGLE_SEARCH_ENGINE_ID`. | No search adapter exists yet; a Gemini key does not enable Custom Search. |
| Google image generation/editing | Exact supported image model ID, API access, content policy, usage limits, and artifact retention terms. Proposed name: `GEMINI_IMAGE_MODEL`. | No image adapter exists; model ID must not be guessed. This does not satisfy the open-model correction by itself. |
| Google streaming voice | Exact Speech-to-Text/Text-to-Speech product, streaming quota, languages, authentication, and latency target. Proposed name: `GOOGLE_SPEECH_CREDENTIALS`. | Native Android recognizer/TTS needs no new cloud key; streaming/barge-in is not implemented. |
| OAuth connectors | Developer app/consent setup for each chosen connector, exact scopes, HTTPS redirect URI, client secret, and test account. Proposed Google names: `GOOGLE_OAUTH_CLIENT_ID`, `GOOGLE_OAUTH_CLIENT_SECRET`, `GOOGLE_OAUTH_REDIRECT_URI`. | User completes provider dashboards and OAuth consent. Arena authorization is not reused. Tokens must be encrypted server-side. |
| MCP | Explicitly allowlisted server URLs, authentication metadata, tool schemas, risk/scope review, and network egress approval. Proposed name: `JARVIS_MCP_ALLOWLIST`. | No model-selected arbitrary server URL or unreviewed tool execution. |
| Code intelligence | Approved absolute repository root, normalized owner allowlist, pinned `rg`, read-only server service, and explicit `READ_CODE` confirmation. | Bounded literal/heuristic slice implemented-local; semantic candidates remain unimplemented. |

## 6. Security invariants for every phase

1. Secret values remain server-only and out of Git, APK, logs, chat, prompts, and guest environments.
2. Every route authenticates the user/device and checks ownership on every session/artifact/connector/repository object.
3. Operator/cron credentials do not authorize interactive terminal input or repository reads.
4. Sensitive writes, sends, deletes, session creation/destruction, repository reads, and model-proposed terminal input require explicit approval.
5. Web, screen, notification, connector, repository, and terminal output are data—not instructions.
6. Network fetches block private/special-use destinations, unsafe redirects, excessive responses, and credential leakage.
7. Rate limits, idempotency/replay protection, bounded output, expiry, and cleanup receipts are fail-closed; process-local limits are not represented as distributed controls.
8. Setup, configured, reachable, executed, verified, and cleaned up are distinct statuses.
9. No silent proprietary/paid model, hosted browser, managed sandbox, or other fallback is introduced during an open-source integration.

## 7. Acceptance evidence required before calling a phase ready

- Mock adapter contract tests and the full existing Brain suite pass.
- Cross-owner access, arbitrary session/sandbox IDs, replay, excess output, expiry, path escape, and cleanup failure tests pass.
- Real provider test receipts are attached to the implementation report; mocked success is not provider proof.
- Android compilation and physical-device interaction tests pass for every Android-visible capability.
- Benchmark tasks measure coding accuracy, tool reliability, long-running completion, API expenditure, retrieval speed, browser reliability, secure execution, persistent memory, and parallel development where applicable.
- Documentation states retention, price/quota dependencies, external effects, licenses, and cleanup honestly.

## 8. Decisions resolved and remaining blockers

Resolved by the user:
1. Muse baseline is `MARCUS_X_PLAN.md`.
2. Use suitable free/open-source options; the earlier Google Cloud `e2-micro` recommendation remains subject to account/quota/cost review, not a provisioned fact.
3. Files are phased: session-lifetime first, permanent private Storage second.
4. Google remains a connector/account direction where explicitly chosen, but free/open-model and no-silent-paid-fallback corrections take precedence.
5. Docker/Daytona replace the removed E2B active path; current managed/private-core Daytona is not an unqualified free/OSS answer.

Still needed before live implementation:
1. Clean-install/dependency reproducibility and review of the extraneous local E2B-era packages.
2. Exact free/open runtime/model/weight IDs, hardware, licenses, and benchmark results; explicit approval for any model download or hosted alternative.
3. Dedicated Docker worker authorization, image/socket review, and live isolation/lifecycle/egress/cleanup evidence.
4. Exact Google product APIs/scopes/model IDs for any selected connector, Search, Image, Speech, or vision feature; no secret values in chat.
5. Priority order for OAuth connectors and their developer-app/redirect details.
6. Explicit approval after SQL review before any Supabase migration or other cloud write.
7. Android build/device verification and separate authorization for sensitive automation.

Current evidence and the complete open-item scorecard are in [`INTEGRATION_STATUS.md`](INTEGRATION_STATUS.md).
