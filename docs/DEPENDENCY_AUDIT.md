# Dependency audit

**Checkpoint:** 2026-12-18
**Scope:** existing Brain, Android, local system tools, and proposed expansion dependencies.
**Method:** manifest/lockfile inspection, active-import search, local `npm ls`, local binary version checks, GitHub repository metadata, and actual license endpoints/files for special cases. No package was installed for this audit.

## 1. Executive result

- The Brain manifest has **no runtime or development npm dependencies**. It uses Node built-ins and Node's built-in test runner.
- E2B was removed from `brain/package.json` and `brain/package-lock.json`; legacy E2B adapter/test paths were removed earlier. Active Brain source no longer selects E2B. Unsupported-provider negative tests intentionally retain the string `e2b`.
- The existing local `brain/node_modules` is **not clean**: `npm ls --depth=0` reports `e2b@2.68.0` and related packages as extraneous. This does not prove active use, but it does prove that the directory cannot be treated as a reproducible release artifact.
- `@daytona/sdk` is not declared in the manifest/lockfile and is not present in local `node_modules`. The legacy Daytona adapter's dynamic import therefore remains a setup requirement, not a working installed integration.
- The new code-intelligence slice adds **zero npm dependencies**. It uses the pre-existing system `rg` binary and Node built-ins.
- No new Android dependency, Python package, model, browser binary, container image, or cloud resource was installed/provisioned in this checkpoint.

## 2. Current Brain manifest and lockfile

### `brain/package.json`

| Item | Audited value | Consequence |
|---|---|---|
| Runtime | Node `>=22.19.0` | Use a supported Node 22.19+ worker; older Node declarations must not be used for the new sandbox/code paths. |
| Scripts | `start`, `dev`, `test`, `bench:code-intelligence` | Tests use `node --test test/*.test.mjs`; benchmark is separate so timing never makes the unit suite flaky. |
| `dependencies` | Absent/empty | No express, E2B, Daytona, LLM SDK, Playwright, or observability package is declared. |
| `devDependencies` | Absent/empty | No Vitest/ESLint/Promptfoo dependency is currently installed. |

### `brain/package-lock.json`

The lockfile is lockfileVersion 3 and contains only the root `jarvis-brain` package with the Node engine declaration. It has no E2B or Daytona package entry. `npm audit --omit=dev --ignore-scripts` reported **0 vulnerabilities** for this declared lockfile (`/tmp/jarvis-npm-audit-final.txt`); that result does not scan the extraneous local directory. A clean `npm ci` in an isolated copy is still the required reproducibility check; it was not run against the dirty workspace.

### Active import boundary

Brain source imports Node built-ins such as `node:http`, `node:fs`, `node:crypto`, `node:child_process`, and local `.mjs` modules. The new code-intelligence process spawn uses `shell:false`, fixed argument arrays, a sanitized child environment, and no caller-provided executable/path/root. Docker communication uses the server-side Unix socket client; no host-shell fallback or browser/Android Docker socket access is permitted.

## 3. Local install versus declared dependency

The following local `npm ls --depth=0` finding is deliberately recorded rather than hidden:

```text
@bufbuild/protobuf@2.17.0       extraneous
@connectrpc/connect-web@2.4.1  extraneous
@connectrpc/connect@2.4.1      extraneous
@e2b/dockerfile-utils@0.1.3    extraneous
e2b@2.68.0                     extraneous
... other related transitive packages ... extraneous
@daytona/sdk                   absent
```

Implications:

1. Manifest/lock removal and legacy source deletion are complete, but the old local directory still contains code that must not be shipped or imported.
2. No active `brain/src` or `brain/api` E2B adapter/import remains; remaining E2B strings are negative tests or historical/migration documentation.
3. Do not run a broad `npm prune`, `rm -rf`, reset, or clean against the preserved dirty workspace as a shortcut. Reproduce from the lockfile in a separate clean directory/container, inspect the result, and then replace build artifacts through the normal release process.
4. The Daytona package inspected under `/tmp/daytona-sdk-inspect` was a temporary package inspection only. It is not a repository dependency and did not make a live provider call.

## 4. External system tools

| Tool | Local evidence | Declaration/deployment status |
|---|---|---|
| **ripgrep** | `rg --version` reports `ripgrep 13.0.0`; real fixture searches and the local benchmark ran successfully. BurntSushi/ripgrep metadata reports Unlicense. | Not represented in npm's lockfile. A worker must explicitly install/pin and verify `rg`; `JARVIS_RG_PATH` is an optional server-only override. Missing binary fails closed with `CODE_SEARCH_UNAVAILABLE`. |
| **Docker Engine** | No daemon call was made. Fake Unix-socket HTTP/upgrade servers exercised the client transport. | No Docker CLI or npm Docker package is used. A dedicated worker needs an explicitly authorized socket, image, daemon configuration, and live security tests. |
| **Bash** | Local wrapper test executes `/bin/bash` for output-bound/exit-code behavior. | This tests the generated guest wrapper locally; it is not proof of container isolation or a live Docker guest. |
| **Android/Gradle/JDK** | Project declares JDK 17, Android SDK 35, AGP 8.5.2, Kotlin 2.0.20. | No Android build or device test ran in this session. Do not infer APK compatibility from Kotlin source edits. |

## 5. Existing Android direct declarations

`android/app/build.gradle.kts` and `android/build.gradle.kts` declare:

- AGP `8.5.2`; Kotlin Android and Compose plugins `2.0.20`.
- JUnit `4.13.2` (test only).
- AndroidX core KTX `1.13.1`, lifecycle runtime KTX `2.8.6`, activity Compose `1.9.2`.
- Compose BOM `2024.09.03`, Compose UI/tooling-preview/material3.
- WorkManager `2.9.1`; kotlinx-coroutines-android `1.8.1`.

These are existing declarations, not new additions from the expansion slice. Their transitive dependency graph and every license file have not been audited here; no blanket “all open source” claim is made. Appium, Playwright, Browser Use, and other automation/browser libraries are **not** declared.

## 6. Proposed dependencies: install decision register

The full candidate/license matrix is in [`OPEN_SOURCE_ARSENAL.md`](OPEN_SOURCE_ARSENAL.md). This register prevents accidental duplication:

| Subsystem | Current decision | Required before installation |
|---|---|---|
| Code search | Keep the implemented ripgrep slice; no npm package. | Approved root/owners, binary pin, focused/full tests, benchmark. |
| Semantic code intelligence | Tree-sitter, Serena, ast-grep, Semgrep, and LSP are candidates only. | Choose one measured use case; inspect grammar/server licenses, native builds, accuracy, and copyleft obligations. |
| Orchestration | Pydantic AI, LangGraph, MCP Python SDK, FastMCP are not installed. | Compare against existing planner/scheduler; choose one path; do not install both MCP SDK and FastMCP by default. |
| Memory | Existing Supabase/PostgreSQL/pgvector foundation first; Mem0 not installed. | Measure recall, recovery, latency, storage, and operations against the existing store. |
| Research | Context7, SearXNG, Crawl4AI, Docling not installed. | Preserve secure fetch/egress controls; review AGPL and document/native dependencies; test citations and malicious input. |
| Browser/automation | Playwright, Browser Use, Appium not installed. | Browser/driver binaries, device authorization, sensitive-action approval, cleanup, and reliability benchmark. |
| Observability | Langfuse, OpenTelemetry, Promptfoo, Sentry not installed. | Define metrics first; review mixed/FSL licenses and self-hosting resources; avoid duplicate tracing stacks. |
| Local models | Ollama/server and model weights not installed or selected. | Verify server and weight licenses, hardware, tool/vision quality, latency, and no-silent-paid-fallback behavior. |

## 7. Compatibility and security review

- **Arena API:** no new connector, OAuth flow, or Arena authorization is assumed. New code routes use the existing paired-device/account authentication boundary and derive owner server-side.
- **Supabase:** no schema or cloud write was made. Any future pgvector/memory/terminal migration needs SQL/RLS review and separate explicit approval.
- **Android:** new capabilities are server-side and optional; no secret, Docker socket, repository root, or ripgrep executable is exposed to the APK. Android compilation and physical-device behavior remain unverified.
- **Secrets:** no secret value was added to source, docs, logs, prompts, APK, or guest environments. `.env.example` contains names/placeholders only.
- **Sensitive actions:** code reading requires explicit `READ_CODE`; terminal execution retains its separate confirmation and owner checks. Future browser/device/write actions need their own explicit authorization.

## 8. Integration procedure and rollback

For every future subsystem:

1. Record the exact package/system binary, version, license file, maintenance signal, and reason it does not duplicate an existing component.
2. Install only that subsystem in an isolated environment; keep optional adapters behind explicit configuration.
3. Run its focused positive **and negative** tests, then the full existing Brain suite. Compile/test Android separately when Android-visible.
4. Record measured task success, latency, tokens where applicable, infrastructure/API cost, and failure modes. Do not substitute library count for intelligence.
5. Keep a rollback patch/configuration flag. A failed optional integration must not silently select a paid/proprietary provider or weaken existing authentication/isolation.

**Audit outcome:** the current code-intelligence integration is dependency-light and locally tested; the broader arsenal remains a gated evaluation plan, not an installed dependency bundle.
