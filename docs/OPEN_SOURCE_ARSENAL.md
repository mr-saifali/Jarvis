# Open-source arsenal — evidence, fit, and adoption boundaries

**Session checkpoint:** 2026-12-18
**Purpose:** evaluate the requested free/open-source expansion without turning a list of libraries into an unsupported “god-level” claim.
**Current delivery:** existing Marcus foundation + Docker/Daytona adapter contracts + a bounded ripgrep code-intelligence slice. Most candidates below are **research candidates, not installed integrations**.

## 1. Rules used for this audit

- Existing manifests and implementation were audited before proposing new packages.
- Repository API metadata (`isArchived`, `pushedAt`, and `licenseInfo`) was checked for the candidates listed below. A recent push or `archived:false` is only a maintenance signal, not a guarantee of security, compatibility, or future maintenance.
- `NOASSERTION` was not interpreted as “unlicensed.” The actual license endpoint/file was inspected for Git, pgvector, Serena, Langfuse, Sentry, Semgrep, and the LSP specification. Daytona's public license endpoint returned 404 and its public repository is archived.
- Free software does not mean free hosting, free model inference, free browser infrastructure, or free operations. Model weights can have a separate license from the inference server.
- No paid subscription, account creation, infrastructure provisioning, cloud write, model pull, or live provider mutation was performed for this audit.
- GPL/AGPL/LGPL/FSL and mixed-core licenses need distribution and legal review before adoption. This document is engineering evidence, not legal advice.

Official repository links are provided so the reviewer can re-check the current license and maintenance state before installation.

## 2. What is actually present now

| Component | Evidence in this checkout | Status and limit |
|---|---|---|
| Brain runtime | `brain/package.json` declares Node `^22.19.0` (minimum 22.19.0, bounded to the 22.x major) and no npm `dependencies` or `devDependencies`; the lockfile contains only the root package. Node built-ins provide HTTP, crypto, files, processes, and tests. | No new npm package was added for code intelligence. A clean install/reproducibility check is still required. |
| ripgrep | `/usr/bin/rg` reports **ripgrep 13.0.0** in this workspace. `BurntSushi/ripgrep` API metadata reports `Unlicense`, `archived:false`. | Real local literal search is implemented and tested. It is an external system binary, not an npm dependency; deployment must install/pin it separately. |
| Docker Engine | `moby/moby` API metadata reports **Apache-2.0**, `archived:false`. Docker create/start/attach/wait/delete contracts and restrictive container options exist. | Mocked transport/lifecycle tests only. No Docker daemon, isolation, egress, persistence, or cleanup run has been verified here. The Unix socket is root-equivalent. |
| Daytona | Legacy `0.190.0` adapter contract exists; `daytonaio/daytona` reports `archived:true`, no license endpoint was available, and the public project notice says current development moved to a private core. | Not counted as satisfying the free/open-source requirement. The SDK is not declared or installed in this checkout; no live Daytona call is claimed. |
| Supabase / PostgreSQL | Existing Supabase schema and memory code remain. `supabase/supabase` metadata reports Apache-2.0; the actual `pgvector/pgvector` license file contains PostgreSQL/University of California permission terms. | Existing foundation only. No new Supabase migration, cloud write, Realtime verification, or pgvector benchmark was performed. |
| Android | Existing Gradle declarations use Android SDK 35, JDK 17, AndroidX, Compose, WorkManager, Kotlin coroutines, and JUnit 4.13.2. | No new Android library was added. Android has not been compiled or run on a physical device in this session; transitive license review remains open. |
| Code intelligence | `brain/src/code-intelligence.mjs`, authenticated `/api/code/*` routes, and `brain/test/code-intelligence.test.mjs`. | Literal textual matches, regex heuristic outlines, and static import specifiers only. Tree-sitter, LSP, Semgrep, semantic references, and diagnostics are explicitly false in status. |

### Local dependency hygiene finding

`npm ls --depth=0` in `brain/` reports the old `e2b@2.68.0` and several related packages as **extraneous** in the existing `node_modules`, even though E2B is absent from the manifest and lockfile and its legacy adapter paths were removed. `@daytona/sdk` is absent. This is a dirty-local-install issue, not evidence that E2B is still an active runtime dependency. Do not use the existing `node_modules` as a clean-release artifact; review and reproduce from the lockfile in a separate clean environment rather than blindly pruning the dirty workspace.

## 3. Candidate arsenal and fit decisions

### Sandbox and browser execution

| Candidate | Official evidence checked | Decision / missing proof |
|---|---|---|
| **Docker / Moby** — [repository](https://github.com/moby/moby) | Apache-2.0 metadata; active repository signal. Docker Engine API create/start/attach and hijacked streams were inspected earlier. | Highest-priority self-hostable sandbox candidate and current primary adapter. Live dedicated-worker authorization, daemon hardening, resource/egress tests, reconnect, and cleanup receipts remain required. |
| **OpenSandbox** — [repository](https://github.com/opensandbox-group/OpenSandbox) | Apache-2.0 metadata; official project describes Docker/Kubernetes lifecycle/execution APIs, SDKs/CLI/MCP, egress controls, credential vault, and snapshot/pause-resume options. | Research candidate only. It needs Docker/Kubernetes and Python operationally and is not automatically a PTY replacement. Compatibility, attack surface, and measurable benefit are unverified. |
| **Git worktrees** — [repository](https://github.com/git/git) | Actual `COPYING` is GPLv2 with project-specific terms; `NOASSERTION` was not treated as unlicensed. | Useful for isolated parallel development, but no worktree manager is implemented. Need owner-scoped paths, cleanup, disk quotas, and concurrent-write tests. |
| **Playwright** — [repository](https://github.com/microsoft/playwright) | Apache-2.0 metadata; active repository signal. | No browser dependency or test has been added/run. Browser binaries, OS dependencies, display/headless behavior, and site reliability need measurement. |
| **Browser Use** — [repository](https://github.com/browser-use/browser-use) | MIT metadata; active repository signal. Official README distinguishes local library/browser/model use from separately priced hosted browsers and inference. | Research candidate only. Do not silently substitute a hosted browser or paid model. Prompt-injection, egress, credentials, and browser cleanup reviews are required. |

### Orchestration and agent communication

| Candidate | Official evidence checked | Decision / duplication control |
|---|---|---|
| **Pydantic AI** — [repository](https://github.com/pydantic/pydantic-ai) | MIT metadata; active repository signal. | Candidate for typed tool/agent contracts. No Python runtime or adapter exists here; benchmark against the current deterministic planner before adoption. |
| **LangGraph** — [repository](https://github.com/langchain-ai/langgraph) | MIT metadata; active repository signal. | Candidate for persistent graph workflows, delegation, and recovery. It must not duplicate the existing scheduler/planner without a measured benefit. |
| **MCP Python SDK** — [repository](https://github.com/modelcontextprotocol/python-sdk) | MIT metadata; active repository signal. | Candidate for explicitly allowlisted MCP servers. No arbitrary model-selected server or unreviewed tool execution is allowed. |
| **FastMCP** — [repository](https://github.com/PrefectHQ/fastmcp) | Apache-2.0 metadata; active repository signal. Standalone FastMCP is separate from the official MCP Python SDK. | Do not install both by default. Choose one after comparing server/client needs, maintenance, and test coverage. No MCP connector is implemented. |

Required orchestration acceptance tests still include decomposition, delegation, parallelism, persistent workflow recovery, discovery, authentication, communication, approval, and failure recovery. A framework name alone does not satisfy them.

### Code intelligence

| Candidate | Official evidence checked | Decision / current boundary |
|---|---|---|
| **ripgrep** — [repository](https://github.com/BurntSushi/ripgrep) | Unlicense metadata; local 13.0.0 binary exercised. | **Implemented narrow slice:** fixed-string search, scoped paths, result/output/time bounds, owner allowlist, confirmation, exclusions, and best-effort snippet redaction. It is not semantic reference resolution. |
| **Tree-sitter** — [repository](https://github.com/tree-sitter/tree-sitter) | MIT metadata; active repository signal. | Candidate for real syntax trees and outlines. Grammars, ABI compatibility, query correctness, and native build requirements are unverified. |
| **Serena** — [repository](https://github.com/oraios/serena) | Actual license overview: Serena application GPL-3.0-or-later; SolidLSP MIT; combined distributions are GPL as a whole. | Research only. GPL distribution obligations and LSP backend choice need review. The paid JetBrains backend must not be substituted for the free LSP backend. |
| **ast-grep** — [repository](https://github.com/ast-grep/ast-grep) | MIT metadata; active repository signal. | Candidate for structural search/rewrite rules. No rules, binary, or accuracy benchmark exists yet. |
| **Semgrep** — [repository](https://github.com/semgrep/semgrep) | Actual license endpoint reports LGPL-2.1; active repository signal. | Candidate for security rules only after license/rule review. It is not implemented and must not be described as a current diagnostic capability. |
| **Language Server Protocol** — [repository](https://github.com/microsoft/language-server-protocol) | The specification repository's actual license is CC-BY-4.0; each server/client implementation has its own license. | LSP definitions/references/diagnostics are not implemented. Select and audit a specific free LSP server per language rather than treating the protocol repository as the server. |

### Memory and repository knowledge

| Candidate | Official evidence checked | Decision |
|---|---|---|
| **Existing Supabase/PostgreSQL** — [Supabase](https://github.com/supabase/supabase) | Supabase Apache-2.0 metadata; existing schema/code inspected previously. | Prefer extending the existing owner-scoped store before adding another memory system. RLS, migrations, backup, and live recovery tests remain required. |
| **pgvector** — [repository](https://github.com/pgvector/pgvector) | Actual license file inspected; PostgreSQL-style permission terms, not “unlicensed.” | Existing schema foundation is relevant, but no live index, recall, latency, or storage benchmark has run. |
| **Mem0 OSS** — [repository](https://github.com/mem0ai/mem0) | Apache-2.0 metadata; active repository signal. | Do not add by default. Adopt only if a repeatable task set shows better memory recall/recovery than the existing Supabase/PostgreSQL design, including operational cost. |

Full-text search, structured project memory, compression, repository indexing, session recovery, retention, and owner isolation are acceptance criteria—not features implied by installing pgvector or Mem0.

### Research and document ingestion

| Candidate | Official evidence checked | Decision |
|---|---|---|
| **Context7** — [repository](https://github.com/upstash/context7) | MIT metadata; active repository signal. | Candidate for versioned library documentation. No Context7 client, index, citation test, or hosted/free-tier assumption is implemented. |
| **SearXNG** — [repository](https://github.com/searxng/searxng) | AGPL-3.0 metadata; active repository signal. | Self-hostable research candidate, but AGPL/network-use and operations review is required. Public instances are not guaranteed free, private, or reliable. |
| **Crawl4AI** — [repository](https://github.com/unclecode/crawl4ai) | Apache-2.0 metadata; active repository signal. | Candidate for bounded public-page extraction. Existing secure fetch/private-address/redirect controls must remain in front of it; no crawler is installed. |
| **Docling** — [repository](https://github.com/docling-project/docling) | MIT metadata; active repository signal. | Candidate for PDF/document conversion. Native dependencies, document accuracy, malicious files, resource limits, and storage retention are unverified. |

### Testing and observability

| Candidate | Official evidence checked | Decision |
|---|---|---|
| **Pytest** — [repository](https://github.com/pytest-dev/pytest), **Vitest** — [repository](https://github.com/vitest-dev/vitest), **ESLint** — [repository](https://github.com/eslint/eslint), **Ruff** — [repository](https://github.com/astral-sh/ruff) | Each reports MIT metadata and an active repository signal. | Use only for the corresponding new Python/JS subsystem; do not replace the existing Node test runner without a migration reason. No new linter/test dependency was installed. |
| **Langfuse** — [repository](https://github.com/langfuse/langfuse) | Actual license file: content outside designated `ee/` paths is MIT Expat; designated enterprise paths have separate terms. | Optional tracing candidate only. Self-hosting has infrastructure/operations cost and enterprise modules must not be represented as open source. |
| **OpenTelemetry JS** — [repository](https://github.com/open-telemetry/opentelemetry-js) | Apache-2.0 metadata; active repository signal. | Candidate for vendor-neutral latency/token/task metrics. No collector, exporter, dashboard, or live trace pipeline exists. |
| **Promptfoo** — [repository](https://github.com/promptfoo/promptfoo) | MIT metadata; active repository signal. | Candidate for repeatable model/task evaluations. No eval suite or model provider has been selected/run. |
| **Sentry** — [repository](https://github.com/getsentry/sentry) | Actual `LICENSE.md` is **FSL-1.1-Apache-2.0**, not OSI open source during the initial two-year period; competing hosted use is restricted. Official self-hosted guidance lists substantial minimum resources. | Do not label Sentry self-hosting simply “free open source.” Defer unless its operational value justifies the license and infrastructure review. |

### Automation and local models

| Candidate | Official evidence checked | Decision |
|---|---|---|
| **Appium** — [repository](https://github.com/appium/appium) | Apache-2.0 metadata; active repository signal. | Future Android/iOS automation candidate only. No Appium server, driver, device farm, or test exists. Sensitive actions require explicit per-action authorization. |
| **Ollama** — [repository](https://github.com/ollama/ollama) | MIT metadata for the server; official OpenAI-compatible API documentation was inspected earlier. | Candidate for local inference, not a current integration. No model was pulled/run. Exact model IDs, weight licenses, hardware sizing, tool calling, vision quality, and latency remain unselected/unverified. Ollama Cloud must not be a silent fallback. |

## 4. Adoption order (one subsystem at a time)

1. **Preserve and reproduce the current base:** clean-install Brain from the lockfile, resolve the extraneous local E2B artifact outside the dirty workspace, rerun all tests, and compile Android when tooling is available.
2. **Keep the bounded code-intelligence slice modular:** it is already implemented without a new npm package. Enable it only for an explicitly approved repository root and owner allowlist; run its focused tests, full suite, and benchmark after any change.
3. **Select and measure a local/open model path before adding orchestration frameworks:** record model/weight license, hardware, tool-call reliability, vision quality, latency, tokens, and task success. No silent proprietary/paid fallback.
4. **Verify Docker on a separately authorized dedicated worker:** live isolation, network-none enforcement, non-root execution, output/backpressure, reconnect, expiry, and deletion receipts are gates. Daytona does not satisfy the free/OSS gate by assertion.
5. **Benchmark semantic code intelligence before choosing Tree-sitter/Serena/ast-grep/Semgrep/LSP:** compare retrieval correctness and latency against the current literal/heuristic baseline; review copyleft and native dependencies.
6. **Extend existing memory before adding Mem0**, then evaluate research, orchestration, observability, and Appium independently. Each integration needs its own tests, cost record, rollback path, and explicit sensitive-action policy.

## 5. Evidence limits

The repository API and license files establish what was published at audit time; they do not establish that a candidate works with Arena, this Supabase schema, Android, or the intended hardware. No candidate below the “actually present” section should be described as installed, live, secure, or beneficial until its own implementation and acceptance tests exist.
