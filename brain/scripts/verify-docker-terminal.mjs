#!/usr/bin/env node
/**
 * MARCUS live Docker terminal verification harness.
 *
 * Runs the *real* Docker Engine API (Unix socket only) through the real
 * DockerTerminalAdapter + PersistentTerminalService against a real Docker
 * daemon and produces a machine-readable receipt proving (or disproving) the
 * declared sandbox contract:
 *
 *   - daemon reachable, guest image present
 *   - persistent Bash PTY: create → input → output → reconnect → destroy
 *   - isolation: non-root uid (65534), read-only rootfs, network-none,
 *     dropped capabilities, no-new-privileges
 *   - cleanup: container deleted after destroy, no orphan left behind
 *
 * NEVER run this on a shared host. Requires a dedicated worker:
 *   JARVIS_DOCKER_ALLOW_SANDBOX=true
 *   JARVIS_DOCKER_SOCKET=unix:///var/run/docker.sock
 *   JARVIS_DOCKER_IMAGE=debian:bookworm-slim
 *
 * Usage:
 *   node scripts/verify-docker-terminal.mjs [--out receipt.json] [--json]
 */
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { DockerTerminalAdapter, dockerSocketPath, dockerImage } from "../src/terminal/docker-adapter.mjs";
import { PersistentTerminalService } from "../src/terminal/service.mjs";
import { MemoryTerminalStore } from "../src/terminal/store.mjs";
import { TERMINAL_CONFIRM, TERMINAL_LIMITS } from "../src/terminal/contracts.mjs";

const OWNER = "device:live-verifier";
const CONTAINER_NAME_PREFIX = "marcus-";

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

async function readUntil(service, sessionId, cursorRef, marker, timeoutMs = 10000) {
  const deadline = Date.now() + timeoutMs;
  let text = "";
  while (Date.now() < deadline) {
    const polled = await service.pollOutput({
      owner: OWNER,
      sessionId,
      after: cursorRef.cursor,
      limit: 100
    });
    const chunks = polled?.output?.chunks || [];
    for (const chunk of chunks) text += chunk.data ?? "";
    if (polled?.output?.nextCursor !== undefined) cursorRef.cursor = polled.output.nextCursor;
    if (text.includes(marker)) break;
    await sleep(120);
  }
  return text;
}

async function sendProbe(service, sessionId, command, marker, cursorRef, timeoutMs = 10000) {
  const sent = await service.sendInput({
    owner: OWNER,
    sessionId,
    body: {
      data: `${command}\n`,
      confirm: TERMINAL_CONFIRM.INPUT,
      idempotencyKey: `probe-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`
    }
  });
  if (!sent.ok) return { ok: false, sent, text: "" };
  const text = await readUntil(service, sessionId, cursorRef, marker, timeoutMs);
  return { ok: text.includes(marker), sent, text };
}

function parseProbe(text) {
  // Guest echoes are wrapped by a PTY, so messages can include \r and ANSI
  // sequences. Only structured `MARCUS_*` key=value lines are trusted.
  const lines = String(text || "")
    .replace(/\u001b\[[0-9;?]*[ -/]*[@-~]/g, "")
    .replace(/\r/g, "\n")
    .split("\n")
    .map((line) => line.trim())
    .filter((line) => line.startsWith("MARCUS_"));
  const values = {};
  for (const line of lines) {
    const match = line.match(/^MARCUS_([A-Z0-9_]+)=(.*)$/);
    if (match) values[match[1]] = match[2].trim();
  }
  return values;
}

function summarize(checks) {
  const failed = checks.filter((check) => check.ok !== true);
  return {
    ok: failed.length === 0 && checks.every((check) => check.ok === true),
    passed: checks.filter((check) => check.ok === true).length,
    failed: failed.map((check) => check.id),
    checks
  };
}

export async function verifyDockerTerminal({
  env = process.env,
  engine = null,
  ownSessionIdempotencyKeyPrefix = "verify",
  log = () => {}
} = {}) {
  const startedAt = new Date().toISOString();
  const checks = [];
  const record = (id, ok, detail = undefined) => {
    const check = { id, ok: ok === true, ...(detail !== undefined ? { detail } : {}) };
    checks.push(check);
    log(`${check.ok ? "PASS" : "FAIL"} ${id}${detail !== undefined ? `: ${detail}` : ""}`);
    return check.ok;
  };

  let socketPath;
  let image;
  try {
    socketPath = dockerSocketPath(env);
    image = dockerImage(env);
    record("docker_config_valid", true, { image });
  } catch (error) {
    record("docker_config_valid", false, error?.code || error?.message || "invalid_docker_config");
    return {
      ok: false,
      provider: "docker",
      liveVerified: false,
      startedAt,
      finishedAt: new Date().toISOString(),
      reason: "config_invalid",
      checks
    };
  }

  if (String(env.JARVIS_DOCKER_ALLOW_SANDBOX || "") !== "true") {
    record(
      "docker_sandbox_enabled",
      false,
      "Set JARVIS_DOCKER_ALLOW_SANDBOX=true only on a dedicated, explicitly authorized worker."
    );
    return {
      ok: false,
      provider: "docker",
      liveVerified: false,
      startedAt,
      finishedAt: new Date().toISOString(),
      reason: "sandbox_disabled",
      note: "Docker sandbox opt-in is not enabled on this host. Nothing was verified against a live engine.",
      checks
    };
  }
  record("docker_sandbox_enabled", true);

  const adapter = new DockerTerminalAdapter({ env, engine });
  const store = new MemoryTerminalStore();
  const service = new PersistentTerminalService({ adapter, store });

  let sessionId = null;
  let sandboxId = null;
  let engineRef = null;
  let cleanupConfirmed = false;
  let detailNote = null;

  try {
    try {
      // Ensure the adapter has initialized its engine (or keeps the injected
      // fake engine in tests). Config errors were already recorded above.
      adapter.config();
      engineRef = adapter.engine;
      if (!engineRef || typeof engineRef.json !== "function") {
        throw Object.assign(new Error("Docker Engine client is unavailable."), { code: "DOCKER_ENGINE_UNAVAILABLE" });
      }
      const version = await engineRef.json("GET", "/version");
      record("docker_daemon_reachable", true, {
        apiVersion: version?.data?.ApiVersion || null,
        serverVersion: version?.data?.Version || null,
        os: version?.data?.Os || null,
        arch: version?.data?.Arch || null
      });
    } catch (error) {
      record("docker_daemon_reachable", false, error?.code || error?.name || "daemon_unreachable");
      detailNote = "Docker daemon is not reachable from this host. Nothing was verified against a live engine.";
      return {
        ok: false,
        provider: "docker",
        liveVerified: false,
        startedAt,
        finishedAt: new Date().toISOString(),
        reason: "daemon_unreachable",
        note: detailNote,
        checks
      };
    }

    try {
      const inspectedImage = await engineRef.json("GET", `/images/${encodeURIComponent(image)}/json`);
      record("docker_image_present", Boolean(inspectedImage?.data?.Id), { image });
    } catch (error) {
      record("docker_image_present", false, { image, code: error?.code || "image_missing" });
      detailNote = `Guest image ${image} is not present locally. Pull it explicitly, then rerun this harness.`;
      return {
        ok: false,
        provider: "docker",
        liveVerified: false,
        startedAt,
        finishedAt: new Date().toISOString(),
        reason: "image_missing",
        note: detailNote,
        checks
      };
    }

    const created = await service.createSession({
      owner: OWNER,
      body: {
        name: "live-verification",
        ttlMs: TERMINAL_LIMITS.minSessionTtlMs,
        idleTimeoutMs: TERMINAL_LIMITS.minIdleTimeoutMs,
        cols: 100,
        rows: 30,
        confirm: TERMINAL_CONFIRM.CREATE,
        idempotencyKey: `${ownSessionIdempotencyKeyPrefix}-create-${Date.now()}`
      }
    });
    if (!created.ok || !created.session?.id) {
      record("terminal_session_created", false, {
        code: created.code || null,
        cleanupStatus: created.cleanupStatus || null
      });
      return {
        ok: false,
        provider: "docker",
        liveVerified: false,
        startedAt,
        finishedAt: new Date().toISOString(),
        reason: "session_create_failed",
        checks
      };
    }
    sessionId = created.session.id;
    record("terminal_session_created", true);

    const listed = await service.listSessions({ owner: OWNER });
    const sessionRecord = listed.sessions.find((item) => item.id === sessionId);
    // publicTerminalSession intentionally omits provider IDs; read the private
    // store row only inside this server-side verifier.
    const privateSession = await store.getSession(sessionId);
    sandboxId = privateSession?.sandboxId || null;
    record("terminal_provider_receipt_valid", Boolean(sandboxId) && sessionRecord?.status === "active", {
      hasSandboxId: Boolean(sandboxId),
      status: sessionRecord?.status || null
    });

    if (sandboxId) {
      try {
        const inspected = await engineRef.json("GET", `/containers/${encodeURIComponent(sandboxId)}/json`);
        const cfg = inspected?.data?.Config || {};
        const host = inspected?.data?.HostConfig || {};
        const state = inspected?.data?.State || {};
        record("container_running", state.Running === true, { running: state.Running === true });
        record("container_non_root_user", String(cfg.User || "").startsWith("65534:"), { declaredUser: cfg.User || null });
        record("container_readonly_rootfs", host.ReadonlyRootfs === true, { readonlyRootfs: host.ReadonlyRootfs ?? null });
        record("container_network_none", host.NetworkMode === "none", { networkMode: host.NetworkMode || null });
        record(
          "container_capabilities_dropped",
          Array.isArray(host.CapDrop) && host.CapDrop.includes("ALL"),
          { capDrop: Array.isArray(host.CapDrop) ? host.CapDrop : null }
        );
        record(
          "container_no_new_privileges",
          Array.isArray(host.SecurityOpt) && host.SecurityOpt.some((opt) => String(opt).includes("no-new-privileges")),
          { securityOpt: Array.isArray(host.SecurityOpt) ? host.SecurityOpt : null }
        );
        record(
          "container_no_host_binds",
          !("Binds" in host) && !("Mounts" in host),
          { bindsPresent: "Binds" in host, mountsPresent: "Mounts" in host }
        );
      } catch (error) {
        record("container_inspection", false, error?.code || error?.name || "inspect_failed");
      }
    }

    const cursorRef = { cursor: 0 };
    const identity = await sendProbe(
      service,
      sessionId,
      "printf 'MARCUS_UID=%s\\nMARCUS_USER=%s\\nMARCUS_HOSTNAME=%s\\nMARCUS_ID_DONE=1\\n' \"$(id -u)\" \"$(id -un)\" \"$(hostname)\"",
      "MARCUS_ID_DONE=1",
      cursorRef
    );
    const identityValues = parseProbe(identity.text);
    record("guest_uid_65534", identity.ok && identityValues.UID === "65534", { uid: identityValues.UID || null });

    const writeProbe = await sendProbe(
      service,
      sessionId,
      "(touch /etc/marcus-should-fail 2>&1 || true); echo MARCUS_WRITE_DONE=1",
      "MARCUS_WRITE_DONE=1",
      cursorRef
    );
    const writeBlocked = /Read-only file system|Permission denied/i.test(writeProbe.text);
    record("guest_rootfs_write_denied", writeProbe.ok && writeBlocked, {
      observedReadOnlyOrDenied: writeBlocked
    });

    const networkProbe = await sendProbe(
      service,
      sessionId,
      "(bash -c 'exec 3<>/dev/tcp/1.1.1.1/80' 2>&1 || true); echo MARCUS_NET_DONE=1",
      "MARCUS_NET_DONE=1",
      cursorRef
    );
    const networkFailed = /Network is unreachable|Connection refused|No such file or directory|timed out/i.test(networkProbe.text);
    record("guest_network_unreachable", networkProbe.ok && networkFailed, {
      observedNetworkFailure: networkFailed
    });

    const tmpProbe = await sendProbe(
      service,
      sessionId,
      "echo hello-from-marcus > /tmp/probe.txt && cat /tmp/probe.txt && echo MARCUS_TMP_DONE=1",
      "MARCUS_TMP_DONE=1",
      cursorRef
    );
    record("guest_tmp_writable", tmpProbe.ok && tmpProbe.text.includes("hello-from-marcus"), {
      observedOutput: tmpProbe.text.includes("hello-from-marcus")
    });

    const disconnected = await adapter.disconnectAll();
    const reconnect = await service.reconnectSession({
      owner: OWNER,
      sessionId,
      body: {
        confirm: TERMINAL_CONFIRM.RECONNECT,
        idempotencyKey: `${ownSessionIdempotencyKeyPrefix}-reconnect-${Date.now()}`
      }
    });
    record("terminal_ptyless_reconnect_succeeds", reconnect.ok === true, {
      disconnectedTransports: disconnected,
      status: reconnect?.session?.status || null,
      code: reconnect?.code || null
    });

    if (reconnect.ok) {
      const afterReconnect = await sendProbe(
        service,
        sessionId,
        "cat /tmp/probe.txt && echo MARCUS_PERSIST_DONE=1",
        "MARCUS_PERSIST_DONE=1",
        cursorRef
      );
      record(
        "guest_files_persist_across_reconnect",
        afterReconnect.ok && afterReconnect.text.includes("hello-from-marcus"),
        { observedOutput: afterReconnect.text.includes("hello-from-marcus") }
      );
    }

    await adapter.disconnectAll().catch(() => {});
    const destroyed = await service.destroySession({
      owner: OWNER,
      sessionId,
      body: {
        confirm: TERMINAL_CONFIRM.DESTROY,
        idempotencyKey: `${ownSessionIdempotencyKeyPrefix}-destroy-${Date.now()}`
      }
    });
    const cleanupStatus = destroyed?.session?.cleanupStatus || destroyed?.cleanupStatus || destroyed?.receipt?.cleanupStatus || null;
    cleanupConfirmed = cleanupStatus === "destroyed" || cleanupStatus === "already_absent";
    record("terminal_session_destroyed", destroyed.ok === true && cleanupConfirmed, {
      cleanupStatus,
      status: destroyed?.session?.status || null
    });

    if (sandboxId) {
      let containerGone = false;
      try {
        await engineRef.json("GET", `/containers/${encodeURIComponent(sandboxId)}/json`);
        containerGone = false;
      } catch (error) {
        containerGone = error?.status === 404;
      }
      record("container_cleanup_confirmed", containerGone, { containerGone });
    }

    const passedAll = checks.length > 0 && checks.every((check) => check.ok === true);
    const receipt = {
      ok: passedAll,
      provider: "docker",
      liveVerified: passedAll,
      startedAt,
      finishedAt: new Date().toISOString(),
      daemon: {
        socketConfigured: Boolean(socketPath),
        apiVersion: checks.find((check) => check.id === "docker_daemon_reachable")?.detail?.apiVersion || null,
        serverVersion: checks.find((check) => check.id === "docker_daemon_reachable")?.detail?.serverVersion || null
      },
      image,
      session: {
        id: sessionId,
        // Never write the raw sandbox ID into the receipt; prove it existed.
        sandboxIdHash: sandboxId ? `sha256:${(await import("node:crypto")).createHash("sha256").update(sandboxId).digest("hex").slice(0, 16)}` : null
      },
      summary: summarize(checks),
      checks,
      note: "Live verification is scoped to the host/daemon/image recorded above. It is not a guarantee for other hosts, images, kernel versions, or multi-replica deployments."
    };
    return receipt;
  } catch (error) {
    record("unexpected_harness_error", false, error?.code || error?.name || "harness_error");
    return {
      ok: false,
      provider: "docker",
      liveVerified: false,
      startedAt,
      finishedAt: new Date().toISOString(),
      reason: "unexpected_error",
      checks
    };
  } finally {
    if (sessionId && !cleanupConfirmed) {
      try {
        await adapter.disconnectAll();
        await service.destroyBySystem(
          { id: sessionId, owner: OWNER },
          "verification_finally"
        );
      } catch {
        // Best effort only; the failed receipt already reports cleanup as unconfirmed.
      }
    }
  }
}

const isMain = (() => {
  try {
    return process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
  } catch {
    return false;
  }
})();

if (isMain) {
  const args = process.argv.slice(2);
  const jsonOnly = args.includes("--json");
  const outIndex = args.indexOf("--out");
  const outFile = outIndex >= 0 ? args[outIndex + 1] : null;
  const receipt = await verifyDockerTerminal({
    env: process.env,
    log: jsonOnly ? () => {} : (line) => console.error(line)
  });
  const text = JSON.stringify(receipt, null, 2);
  if (outFile) fs.writeFileSync(outFile, `${text}\n`);
  console.log(text);
  process.exit(receipt.ok ? 0 : 1);
}
