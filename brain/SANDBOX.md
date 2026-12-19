# Marcus sandbox and terminal guide

## Current status

The active Brain runtime uses **modular Docker and legacy Daytona adapter contracts**. E2B is not an active provider: its manifest/lock entries and legacy adapter paths were removed. Unsupported-provider tests may still mention `e2b` to prove that it is rejected.

This is an implementation checkpoint, not a live security certification:

- One-shot and persistent service/adapter code exists with local fake-provider and fake Unix-socket tests.
- Docker is the primary self-hostable candidate. Its Engine API and restrictive container options are implemented, but no real Docker daemon run has verified isolation, egress, persistence, reconnect, or cleanup here.
- Daytona is a **legacy 0.190.0 adapter only**. The public repository is archived and current core is private. It must not be presented as satisfying the free/open-source requirement without separate evidence and explicit clarification.
- No always-on worker, durable Supabase terminal store, physical Android terminal session, or live provider receipt is verified.
- The full local Brain suite at this checkpoint is **213/213 passing** (`/tmp/jarvis-gemini3-full-production-final.tap`). These tests do not prove live provider behavior.

## Provider selection

One shared selection is used for one-shot and persistent execution:

```dotenv
JARVIS_SANDBOX_PROVIDER=docker
# Optional, but if set it must name the same provider:
JARVIS_TERMINAL_PROVIDER=docker
```

The default selection is `docker`, but Docker execution remains disabled until its explicit opt-in is set. Only `docker` and `daytona` are accepted. Different explicit `JARVIS_SANDBOX_PROVIDER` and `JARVIS_TERMINAL_PROVIDER` values fail with `PROVIDER_CONFIG_CONFLICT`; unsupported values fail with `UNSUPPORTED_SANDBOX_PROVIDER`. There is no silent E2B, managed Daytona, host-shell, or paid-model fallback.

## Docker setup (dedicated worker only)

```dotenv
JARVIS_SANDBOX_PROVIDER=docker
JARVIS_TERMINAL_PROVIDER=docker
JARVIS_DOCKER_ALLOW_SANDBOX=true
JARVIS_DOCKER_SOCKET=unix:///var/run/docker.sock
JARVIS_DOCKER_IMAGE=debian:bookworm-slim
```

Requirements and warnings:

1. Use Node **22.19+** on an always-on, dedicated, explicitly authorized worker for persistent sessions. Vercel/serverless and an Android process must not receive the Docker socket.
2. The Unix Docker socket is **root-equivalent**. Limit socket permissions and worker access, keep the worker patched, and do not expose it through HTTP, browser code, guest environments, or APKs. TCP/SSH Docker hosts are rejected by this client.
3. The selected image must contain `/bin/bash` and the expected utilities. The default image name is configuration, not proof that the image exists locally or has been pulled. Image pull/provenance and vulnerability review are separate operational steps.
4. `JARVIS_DOCKER_ALLOW_SANDBOX=false` (or absent) leaves status at setup required. Setting it to true only declares intent; it does not prove daemon reachability or isolation.
5. The declared container policy includes non-root user `65534:65534`, `NetworkMode:"none"`, read-only root filesystem, dropped capabilities, `no-new-privileges`, memory/CPU/PID limits, a bounded `/tmp` tmpfs, no host binds/mounts, and a clean guest environment. These declarations require live verification.

### Legacy Daytona setup (not the free/OSS default)

```dotenv
JARVIS_SANDBOX_PROVIDER=daytona
JARVIS_TERMINAL_PROVIDER=daytona
DAYTONA_API_URL=https://your-explicitly-approved-api.example
DAYTONA_API_KEY=dashboard-managed-server-only-key
JARVIS_DAYTONA_IMAGE=debian:bookworm-slim
```

The adapter dynamically imports `@daytona/sdk` 0.190.0-compatible APIs, but that SDK is **not declared or installed in this checkout**. Do not assume the adapter is operational. The API key stays in the server dashboard/environment and never enters the APK, chat, logs, source, or guest environment. Managed/private-core Daytona is not silently selected and is not represented as free/open source.

## One-shot API

`GET /api/sandbox/status` reports setup/configuration state, not live health. `POST /api/sandbox/terminal` requires a paired-device or account bearer identity; operator/cron tokens are not accepted for interactive execution. Device identity is derived from the token, and a supplied `deviceId` must match it.

```bash
curl -H "X-Jarvis-Token: $MARCUS_DEVICE_TOKEN" \
  "$MARCUS_BRAIN_URL/api/sandbox/status"

curl -X POST \
  -H "X-Jarvis-Token: $MARCUS_DEVICE_TOKEN" \
  -H "Content-Type: application/json" \
  --data '{"command":"pwd && ls -la","timeoutMs":20000,"confirm":"RUN_SANDBOX"}' \
  "$MARCUS_BRAIN_URL/api/sandbox/terminal"
```

Use real tokens only in a private authorized shell; never paste them into chat or source.

### One-shot limits and receipts

| Control | Current contract |
|---|---|
| Confirmation | Exact `confirm:"RUN_SANDBOX"`; missing confirmation is rejected before provider execution. |
| Owner | Normalized `device:<id>` or `user:<id>`; missing/invalid owners receive 401. |
| Command | Non-empty, maximum 20,000 characters; NUL rejected. |
| Timeout | Default 20,000 ms; allowed integer range 1,000–30,000 ms. |
| Request body | 100,000-byte API cap before command validation. |
| Output | Guest wrapper prefixes plus secondary callbacks and final clipping: 12,000 stdout / 4,000 stderr characters. Excess output is an error receipt, not silent success. |
| Rate backstop | Three accepted runs per owner per 60 seconds per Node process; distributed quota is still required. |
| Guest environment | Fixed minimal environment; Brain secrets and caller environment maps are not forwarded. |
| Lifecycle | Fresh runtime per request; destroy is attempted in `finally`; destroyed/already-absent and unconfirmed cleanup are distinct. |
| Receipt | Exit code, bounded stdout/stderr, duration, provider/mode, error kind, and cleanup state. Success requires exit code 0 and confirmed cleanup. |

Docker one-shot attaches before start, demultiplexes non-TTY stdout/stderr, aborts a pending wait during stream-failure cleanup, and allows a bounded drain for delayed final frames. These paths have fake transport tests; they are not live Docker proof.

## Persistent terminal worker

The persistent service supports named owner-scoped sessions, continuous user-approved input, reconnect/resize/destroy contracts, idempotency keys, output cursors, quotas, expiry, and cleanup state. The worker HTTP contract is under `/v1/sessions` and uses `JARVIS_TERMINAL_WORKER_TOKEN`; the backend must derive `x-jarvis-owner` after its own authentication. The worker token and owner header are trusted backend-to-worker credentials, not APK/browser credentials.

Proposed/configuration names include `JARVIS_TERMINAL_WORKER_URL`, `JARVIS_TERMINAL_WORKER_TOKEN`, and HTTPS/proxy settings. **No production worker deployment or durable Supabase terminal migration is verified.** The JSON store is plaintext, process-local development storage without multi-replica transactions or locking. HTTPS proxy trust and raw-network caller audits remain open.

Model-proposed terminal input is disabled. Every create/input/reconnect/resize/destroy operation has its own confirmation contract; a model cannot type autonomously. Public session receipts omit provider sandbox IDs/PIDs, but server-side logs/stores still require protection.

## Required live verification after explicit approval

Run these only on the approved dedicated worker and inspect complete receipts/logs without recording secrets:

1. **Identity and shell:** `pwd && id && printf 'marcus-check' > /tmp/marcus-check && cat /tmp/marcus-check`. Confirm the expected non-root guest identity, exit 0, and cleanup.
2. **Filesystem lifetime:** verify ephemeral runs do not retain the file; separately verify the intended persistent-session lifetime and explicit deletion. Do not confuse session files with permanent artifacts.
3. **Network:** confirm public/network-none behavior required by the selected policy, and verify loopback, RFC1918, link-local/metadata, and relevant IPv6 destinations fail. Do not use real credentials or metadata values.
4. **Isolation/resources:** attempt to access host paths/socket, escalate privileges, exceed memory/CPU/PID/tmpfs limits, and inspect the host afterward. Expected denial/containment must be observed, not inferred from JSON configuration.
5. **Streaming:** produce split UTF-8 characters, stdout/stderr interleaving, excess output, delayed final frames, slow close, disconnect/reconnect, and stream failure. Verify ordering, bounds, backpressure, and truthful error receipts.
6. **Failure/cleanup:** run a nonzero command, kill the transport, expire a session, and force deletion failure. Unconfirmed cleanup must remain visible and require operator inspection; it must never be shown as success.
7. **Android:** compile the APK and test pairing, confirmation, background/reconnect behavior, and permission boundaries on a physical device. Source-level Kotlin checks are not a substitute.

No live steps above were performed in this workspace. See [`docs/INTEGRATION_STATUS.md`](../docs/INTEGRATION_STATUS.md) for the current evidence matrix and [`docs/COST_ANALYSIS.md`](../docs/COST_ANALYSIS.md) for infrastructure cost boundaries.
