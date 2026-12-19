# Cost analysis — free software is not zero operating cost

**Checkpoint:** 2026-12-18
**Currency:** USD unless a provider quotes otherwise.
**Evidence boundary:** no billing dashboard, Arena balance, cloud invoice, hardware purchase, or provider quota was independently inspected. No paid service was called or provisioned for this work.

## 1. User-provided context is not verified evidence

The user reports an approximately **50%-complete Android-controlled agent** and approximately **$75 prepaid Arena balance**, plus existing Supabase/integrations. These figures are user-provided and unverified in this workspace. They are not treated as available budget, as proof of completion, or as authorization to spend. No Arena balance was checked and no Arena expenditure was made.

## 2. Measured session expenditure

| Item | Measured new expenditure in this session | Evidence / caveat |
|---|---:|---|
| New npm/Python/Android dependencies | **$0** | No new package was installed for the code-intelligence slice or this audit. Existing local extraneous packages were not purchased or used as a live provider. |
| Model inference / paid API calls | **$0** | No model pull, inference call, paid fallback, or provider mutation occurred. Token usage and model cost are therefore **not measured**, rather than estimated as zero forever. |
| Supabase/cloud writes | **$0** | No migration, storage write, Realtime change, secret creation, or account/infrastructure provisioning occurred. Existing hosting costs were not audited. |
| Docker/Daytona/browser live runs | **$0** | Tests use fakes, local Unix-socket HTTP servers, local Bash, and real local ripgrep only. No daemon/provider/browser session was launched. |
| Purchases/subscriptions | **$0** | No subscription, prepaid top-up, or paid subscription was purchased. |
| **Total new session expenditure** | **$0** | This is not a total cost of ownership estimate and does not include existing infrastructure, electricity, hardware, or the user's prepaid balance. |

The local benchmark reports `apiExpenditure: 0` because it makes no API call. That field must not be reused as evidence for model, browser, Docker, or Supabase costs.

## 3. Cost categories that remain unpriced

A real deployment estimate needs all of the following, measured on the selected host and workload:

```text
monthly total =
  compute (CPU/RAM/GPU) +
  persistent disk and backups +
  network egress +
  model inference / tokens +
  browser or device infrastructure +
  observability/storage retention +
  operations, monitoring, and incident time +
  overage / taxes / support
```

Free-tier compute can still have billing-account, eligibility, capacity, egress, and overage conditions. A budget alert is not a hard spending cap. “Free open-source license” covers only the software license; it does not cover any line above.

## 4. Candidate cost and license distinctions

| Candidate | Software/license cost evidence | Infrastructure and usage costs still unknown |
|---|---|---|
| **Docker / Moby** | Moby metadata reports Apache-2.0. | Dedicated worker/VM, image storage, disk, bandwidth, monitoring, backups, and secure operations. Docker socket access is highly privileged; a cheap shared host is not an acceptable security substitute. |
| **OpenSandbox** | Apache-2.0 metadata. | Docker/Kubernetes cluster, Python operations, snapshots, egress controls, storage, and high-availability requirements. No local deployment cost was measured. |
| **Ollama / local open models** | Ollama metadata reports MIT; each model's weights and usage terms must be checked separately. | Model download/storage, RAM/VRAM, CPU/GPU, electricity, context length, tokens, and quality-related retries. No model ID or hardware size is selected. Ollama Cloud or another hosted inference service must not be silently treated as free. |
| **Playwright / Browser Use** | Playwright Apache-2.0 and Browser Use MIT metadata. | Browser binaries, OS packages, display/headless infrastructure, target-site access, local/hosted model inference, and separately priced hosted browsers. The library license does not include those services. |
| **SearXNG** | AGPL-3.0 metadata; license obligations need review. | Self-hosted server, outbound requests, bandwidth, maintenance, and reliability. A public instance may have its own limits/policies and is not guaranteed free or private. |
| **Context7 / Crawl4AI / Docling** | Context7 MIT, Crawl4AI Apache-2.0, Docling MIT metadata. | Documentation hosting/API quotas, crawler compute, target-site restrictions, document conversion CPU/RAM, storage, and egress. No hosted free tier is assumed. |
| **Supabase / pgvector** | Existing project; Supabase metadata Apache-2.0 and pgvector's actual PostgreSQL-style license was inspected. | Existing project plan, database/storage/egress quotas, vector index size, backup, and migration operations. No current invoice or usage measurement is available. |
| **Langfuse** | Actual license file separates MIT Expat core from designated enterprise paths. | Self-hosted database/storage/compute, retention, upgrades, operations, and any commercial enterprise module. Core MIT does not make every module free/open source. |
| **Sentry** | Actual license is FSL-1.1-Apache-2.0, with an initial two-year non-OSI period and competing-hosted-use restriction. | Official self-hosted guidance lists minimum **4 CPU, 16 GB RAM plus 16 GB swap, 20 GB disk, Docker 23.0.0, Compose 2.32.2**, with 32 GB RAM recommended. These are requirements, not a provisioned configuration or a measured monthly price. |
| **Daytona** | Public repository is archived; current core is described as private, and no public license endpoint was available. | Legacy/managed pricing and availability are unverified. It must not be presented as satisfying the free/open-source requirement without explicit clarification and evidence. |
| **Mem0 / orchestration frameworks** | See the license matrix; metadata alone is not a hosting quote. | Vector/database storage, model calls, workflow persistence, queue/worker compute, and operational complexity. Mem0 should be adopted only for measurable benefit over the existing store. |

Official references for the special cases are linked in [`OPEN_SOURCE_ARSENAL.md`](OPEN_SOURCE_ARSENAL.md), including [Sentry self-hosted guidance](https://develop.sentry.dev/self-hosted/) and the [Sentry license](https://github.com/getsentry/sentry/blob/master/LICENSE.md).

## 5. Benchmark and measurement cost plan

The only new measured performance result is a **local real-ripgrep** benchmark on a temporary fixture with 41 source files plus 2 excluded files:

- 15 literal retrieval iterations; all correctness checks passed.
- p50 **5.856 ms**, p95 **6.559 ms**, min **5.315 ms**, max **6.559 ms** in the latest recorded run.
- Scoped retrieval, heuristic extraction, authorization, and exclusion checks passed.
- API expenditure **0**; no model tokens were used.

This is a small single-run local measurement, not a production latency SLA or a coding-accuracy result. It must be repeated on the target host and a representative repository before making capacity decisions.

Before any paid or hosted evaluation, the benchmark harness should record per task:

- task success and correctness, tool-call reliability, and recovery after failure;
- wall-clock latency, long-running completion, and timeout rate;
- input/output tokens and exact provider/model ID;
- API/infrastructure cost and cleanup receipt;
- retrieval latency/recall, browser success rate, secure-execution violations, memory recall/recovery, and parallel-development conflicts.

No such model/browser/live-provider benchmark has run yet; those cells remain **not measured**, not zero-cost or high-quality.

## 6. Spending controls implemented locally; external controls still required

1. The Brain now defaults non-loopback model inference to deny. Explicit `provider:model` routes, positive request/token/USD budgets, pre-fetch reservations, and an operator emergency stop are implemented with mocked tests; no implicit proprietary model or arbitrary provider fallback is selected.
2. The local ledger conservatively retains reservations for unread/failed streams and rejects corrupt state. It is not Supabase, an Arena balance, a provider invoice, or a global cap across isolated serverless filesystems. Loopback usage is excluded from remote totals.
3. Use local/open models and Docker first where they meet measured quality and security requirements; do not silently fall back to proprietary/paid providers. A local model still has compute, storage, electricity, and operations costs.
4. Require separate explicit approval for account creation, infrastructure provisioning, cloud writes, model downloads above an agreed size, and any paid API test. No such approval or expenditure occurred in this session.
5. Set provider hard quotas/spending caps where available, plus budget alerts; verify that the cap actually stops usage. The repository's local guard does not replace provider-side enforcement or distributed coordination.
6. Keep optional integrations disabled by default and record the exact provider/model/image/binary IDs in the test receipt. Measure cleanup and retention costs: delete ephemeral containers, bound transcripts/artifacts, and avoid unnecessary observability retention.
7. Re-run the cost table with real invoices/usage before calling the system “free.” Until then, the honest statement is **no new session expenditure; total operating cost unknown**.
