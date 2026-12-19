# Integration status and verification receipt

**Checkpoint:** 2026-12-18
**Branch:** `arena/00c7a99e-jarvis` (base `6ab9780c9270ffa782a6334c728036bb8d16ed2f`)
**Overall state:** foundation, a bounded code-intelligence vertical slice, and a local fail-closed spending/explicit-model control slice are implemented and locally tested. The requested broad “advanced open-source capability expansion” is **not complete**. No live Docker/Daytona/model/browser/Supabase mutation or paid API expenditure occurred.

## 1. Status vocabulary

- **Implemented-local:** code and automated local/mocked tests exist.
- **Configured-unverified:** configuration can be present, but no live provider/device proof exists.
- **Live-verified:** a trusted real-provider/device receipt exists. No new capability in this checkpoint receives this label.
- **Not implemented:** no claim is made; a repository/library name is not an integration.

## 2. Delivered in this checkpoint

| Area | Implemented-local evidence | Explicit limits / still open |
|---|---|---|
| E2B removal | E2B declaration/lock entries and legacy adapter/test paths were removed earlier. Shared provider selection accepts only `docker`/`daytona`; conflicting explicit provider variables fail with `PROVIDER_CONFIG_CONFLICT`. README, sandbox guidance, and the expansion plan now describe the Docker/legacy-Daytona boundary. | Existing local `node_modules` still contains extraneous E2B packages; clean-install reproducibility is unresolved. Residual E2B strings are removal/audit notes or unsupported-provider negative tests, not setup instructions. |
| One-shot terminal | `RUN_SANDBOX` confirmation, normalized `device:`/`user:` owners, command/timeout/output bounds, per-process rate backstop, sanitized receipts, and cleanup handling. Docker and legacy Daytona runtime contracts have fake-provider tests. | No real daemon/provider execution, guest isolation, egress enforcement, image contents, or provider cleanup proof. The rate map is process-local, not distributed abuse prevention. |
| Docker transport | Unix-socket-only client, attach-before-start, non-TTY demux, restrictive container configuration, abortable requests/waits, delayed-final-frame drain, and stream-failure cleanup regressions. | Fake Unix-socket servers are not Docker. Live PTY/backpressure/reconnect/resource-limit/egress behavior remains unverified. Docker socket access must stay server-only and dedicated. |
| Persistent terminal | Owner-scoped service, confirmations, idempotency, quotas, output cursors/bounds, expiry/cleanup orchestration, JSON/memory stores, and Docker/Daytona adapters have mocked tests. | No always-on deployment, durable Supabase terminal store, multi-replica locking/transactions, real reconnect, or physical Android workflow is verified. JSON persistence is plaintext development storage. |
| Legacy Daytona | Adapter reports `configured_unverified_legacy` and `legacy_oss_core_archived_current_core_private`; persistent/ephemeral deletion settings and receipt validation have fake SDK tests. | Public core is archived/current core private; SDK is absent from the manifest and local install. It is not counted as free/open-source or live. |
| Code intelligence | Real ripgrep fixed-string search; server-controlled absolute root; normalized owner allowlist; `READ_CODE`; scoped paths; source/denied-file exclusions; symlink checks; bounded files/results/output/time; sanitized rg environment; best-effort snippet redaction; heuristic outlines and static import specifiers. Authenticated `/api/code/status`, `/api/code/search`, `/api/code/outline`, `/api/code/dependencies`. | Not Tree-sitter, Serena, ast-grep, Semgrep, LSP, semantic references, diagnostics, or a repository-wide index. Regex outlines can have false positives. Redaction is defense-in-depth, not a guarantee that every possible secret format is detected. |
| Existing application | Previous chat, planning, memory, device, automation, Android, and public-fetch work remains preserved. The full existing Brain suite was rerun after the new changes. | Previous local test success does not verify current cloud behavior, Android compilation, physical-device actions, OAuth connectors, or proprietary/model provider availability. |
| Spending and explicit model routing | Remote inference is default-deny; explicit `provider:model` routes, pre-fetch request/token/USD reservations, persistent emergency stop/resume confirmation, legacy adapter/planner guarding, origin/redirect checks, conservative stream settlement, and corrupted-ledger denial have mocked regressions. Spending denials propagate instead of queuing a generic agent action. | This is a local accounting control, not an Arena/provider balance, invoice, distributed cap, or proof that every deployment path is wired. Provider tokenization/pricing can differ; streamed usage depends on provider events and otherwise retains the reservation floor. No real provider, multi-replica, Android, or Supabase enforcement test ran. Existing saved `llm_config` values were not read or migrated; an operator must review them before remote opt-in. |

### Code-intelligence configuration

Default is disabled. A server operator must explicitly provide:

```dotenv
JARVIS_CODE_INTELLIGENCE=true
JARVIS_CODE_ROOT=/absolute/approved/repository
JARVIS_CODE_OWNERS=["device:approved-phone"]
# Optional: JARVIS_RG_PATH=/usr/bin/rg
```

Every search/outline/dependency request also needs `"confirm":"READ_CODE"`. The API derives `device:<id>` or `user:<id>` from authentication; request-supplied `owner`, `root`, or `repositoryRoot` is rejected. Operator/cron credentials do not authorize repository reads. Status reports `configured_unverified`, `liveVerified:false`, and `semanticAnalysis:false`.

## 3. Automated evidence recorded

### Full Brain suite

Command:

```bash
cd /home/user/Jarvis/brain
npm test
```

Latest result saved at `/tmp/jarvis-gemini3-full-production-final.tap`: **213 tests, 213 pass, 0 fail, 0 cancelled**. This includes the existing code-intelligence, owner-validation, Docker abort/final-frame, timeout/output-flood, catalog, explicit-model, spending API/guard, streaming, and agent-denial checks, plus mocked Gemini 3.8 request/history/signature/thinking-accounting coverage. It is local/mocked evidence, not live infrastructure or provider proof. The earlier 173/173 result is historical and predates the spending-control changes.

`npm audit --omit=dev --ignore-scripts` also reported **0 vulnerabilities** for the declared lockfile (`/tmp/jarvis-npm-audit-final.txt`). This audit does not scan or clean the extraneous packages in the existing local `node_modules`; it is not a clean-install or live-provider security result.

### Focused suites

- Gemini 3.8-related run (`/tmp/jarvis-gemini3-related-production-final.tap`): **68/68 pass**. This includes nine new mocked compatibility regressions plus the existing Gemini, planner, agent, LLM, spending-guard, and spending-API suites. No live provider request was made. See `docs/GEMINI_3_8_PREVIEW.md`.
- `node --test brain/test/spending-guard.test.mjs brain/test/spending-api.test.mjs brain/test/agent.test.mjs` (`/tmp/jarvis-spending-focused-final-3.tap`): **38/38 pass**. Covers default denial, missing budgets, reservations/concurrency, emergency stop/resume, explicit route IDs, origin/redirect rejection, loopback separation, corrupted ledgers, streamed usage, early `[DONE]`, abandoned-stream cancellation, successful/denied SSE API paths, URL credential redaction, and zero commands/fetches on agent spending denial. The broader focused run including LLM/Gemini suites is **54/54** at `/tmp/jarvis-spending-focused-final-2.tap`.
- `node --test brain/test/code-intelligence.test.mjs`: **8/8 pass** after hardening; covers real `rg`, literal metacharacters, scopes, owner/confirmation denial, typed inputs, path traversal, denied files, symlinks, file size, large-line redaction, heuristic extraction, missing/failing rg, short timeouts, output floods, and authenticated API scope escalation.
- Combined Docker/sandbox/code-intelligence/catalog run saved at `/tmp/targeted-hardening-1.tap`: **35/35 pass**. This overlaps with the full-suite count and must not be added to it.
- Docker/sandbox run saved at `/tmp/docker-abort-1.tap`: **15/15 pass**, including pending-wait abortion, cleanup after stream failure, and delayed final-frame drain.
- Direct fake Unix-socket `AbortSignal` coverage is in `brain/test/docker-terminal.test.mjs`; it is a transport test, not a Docker daemon test.

### Local real-ripgrep benchmark

Command:

```bash
cd /home/user/Jarvis/brain
npm run bench:code-intelligence
```

Recorded output: `/tmp/code-intelligence-benchmark-final.json`.

| Task | Result |
|---|---|
| Literal retrieval, 41 source files plus 2 excluded fixtures, 15 iterations | Correctness true; p50 **5.856 ms**, p95 **6.559 ms**, min **5.315 ms**, max **6.559 ms** |
| Scoped retrieval | Correctness true; **5.991 ms** in the latest recorded run |
| Heuristic outline/static imports | Fixture correctness true; `semantic:false` |
| Authorization and exclusions | Correctness true |
| API expenditure | **0**; no API call or model tokens |

This is one small local run, not a representative repository scale test, production SLA, model benchmark, or measure of coding intelligence.

## 4. Requested benchmark scorecard

| Requested measurement | Current result | What is required next |
|---|---|---|
| Coding accuracy | **Not run.** No open model ID, task set, or reference answers selected. | Versioned task set, exact model/weight license, blind reference evaluation, tool-use accuracy, and repeatable scoring. |
| Tool reliability | **Mocked/local only.** 213/213 Brain tests pass in the latest run; real rg fixture checks pass. | Live provider/tool success rate, malformed receipts, timeouts, retries, and failure injection on the target deployment. |
| Long-running completion | **Not run.** | Long tasks with checkpoints, reconnect/recovery, expiry, output backpressure, and cleanup receipts. |
| API expenditure | **0 new session expenditure.** User-reported ~$75 Arena balance is unverified and unused. | Provider invoices/usage, input/output tokens, exact model IDs, infrastructure cost, and hard spending caps. |
| Retrieval speed | **Measured locally for literal rg only:** p50 5.856 ms/p95 6.559 ms on 41 source files plus 2 excluded fixtures. | Representative repository, cold/warm cache, recall/correctness, concurrent load, target hardware, and semantic baseline comparison. |
| Browser reliability | **Not run.** No Playwright/Browser Use/browser binary integration. | Real browser version, target sites, success rate, latency, injection/egress tests, and cleanup. |
| Secure execution | **Static configuration and mocked/transport tests only.** | Live non-root/capability/read-only/network/resource verification, hostile workloads, socket permission audit, and cleanup proof. |
| Persistent memory | **Existing local foundation/tests only; no new live measurement.** | Supabase RLS/migration review, recall/precision, compression, restart recovery, retention/deletion, and latency tests. |
| Parallel development | **Not run.** No Git worktree manager or parallel agent benchmark. | Owner-scoped worktrees, merge/conflict rate, isolation, disk cleanup, and task-success comparison. |

## 5. Known risks and unfinished work

1. **Free/open-model selection and live verification remain open.** Implicit `DEFAULT_MODELS`, Google fallback helpers, and `any_available` routing have been removed; shared/tier routes require `provider:model`, and remote calls are default-deny with local reservations. This does not select or verify a free/open model. Exact local model IDs, weight licenses, hardware, tool support, vision quality, provider price/token accuracy, and live enforcement remain unselected/unverified.
2. **Persistent execution is not live.** Real Docker/Daytona lifecycle, isolation, persistence, reconnect, final-frame behavior under load, backpressure, and provider cleanup remain unverified. Daytona's archived/private-core status is a blocker for an unqualified free/OSS claim.
3. **State is not production-durable.** JSON terminal state is plaintext and process-local; rate limits/idempotency are not multi-replica coordination. Supabase Realtime was previously reported unhealthy; no new cloud check/write occurred.
4. **Dependency reproducibility is unresolved.** Extraneous local E2B packages remain despite manifest/lock removal. Use a clean isolated install for release verification; do not blindly clean the preserved workspace.
5. **Android is uncompiled and unrun.** Kotlin/source changes and receipt tests do not prove APK build, permissions, background behavior, or physical-device safety. Appium is not integrated.
6. **Security review remains broader than this slice.** HTTP proxy trust, adapter-internal raw fetches, any unwired caller, Android validation, secret redaction coverage, streaming provider behavior, multi-replica ledger coordination, and live egress/isolation need independent review. Mocked guard coverage is not proof of universal enforcement.
7. **Most arsenal candidates are not implemented.** Orchestration, semantic code intelligence, Mem0, Context7/SearXNG/Crawl4AI/Docling, observability stacks, browser automation, and Appium remain gated candidates.

## 6. Next gated actions

1. Reproduce a clean Brain install, resolve the extraneous local dependency artifact through the normal release process, and rerun all tests.
2. Select and benchmark a genuinely free/open local model path across chat, planning, routing, extraction, memory, and vision; keep every route explicit and verify provider/token/price accounting before any paid evaluation.
3. After separate dedicated-worker authorization, run live Docker isolation/lifecycle/egress/reconnect/cleanup tests. Do not use Daytona as a silent substitute.
4. Compare semantic code-intelligence candidates against the new literal/heuristic baseline before adding native/copyleft dependencies.
5. Extend and benchmark existing Supabase/PostgreSQL memory before considering Mem0; then evaluate research/orchestration/observability one subsystem at a time.
6. Compile Android and run authorized physical-device tests before exposing any new mobile capability. Require explicit authorization for sensitive browser/device/write actions.

Related documents: [`OPEN_SOURCE_ARSENAL.md`](OPEN_SOURCE_ARSENAL.md), [`DEPENDENCY_AUDIT.md`](DEPENDENCY_AUDIT.md), [`COST_ANALYSIS.md`](COST_ANALYSIS.md), and [`CAPABILITY_EXPANSION.md`](CAPABILITY_EXPANSION.md).
