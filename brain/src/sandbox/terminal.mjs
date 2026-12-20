import crypto from "node:crypto";
import { createSandboxRuntime } from "./runtime.mjs";
import { DockerTerminalAdapter } from "../terminal/docker-adapter.mjs";
import { DaytonaTerminalAdapter } from "../terminal/daytona-adapter.mjs";
import { providerSelection } from "../terminal/provider.mjs";
import { normalizeOwner } from "../terminal/contracts.mjs";

export const SANDBOX_CONFIRMATION = "RUN_SANDBOX";
export const SANDBOX_DEFAULT_TIMEOUT_MS = 20_000;
export const SANDBOX_MAX_TIMEOUT_MS = 30_000;
export const SANDBOX_MAX_COMMAND_CHARS = 20_000;
export const SANDBOX_MAX_INSTALL_TIMEOUT_MS = 120_000;
export const SANDBOX_MAX_PIP_PACKAGES = 10;
export const SANDBOX_MAX_NPM_PACKAGES = 10;
// Registry package specs only: plain names with optional extras/version pins.
// No URLs, no direct references, no shell metacharacters, no index overrides.
export const PIP_PACKAGE_RE = /^[A-Za-z0-9][A-Za-z0-9_.-]*(\[[A-Za-z0-9_,.-]+\])?([<>=!~]=?[A-Za-z0-9_.*+!,-]{1,60})?$/;
export const NPM_PACKAGE_RE = /^(@[a-z0-9][a-z0-9-._~]*\/)?[a-z0-9][a-z0-9-._~]*(@[^\s/@;|&$`"'\\]{1,60})?$/;

// Legacy reference list only. Current Docker/Daytona adapters use network-none
// / networkBlockAll instead of pretending this list is live enforcement.
export const SANDBOX_DENY_OUT = Object.freeze([
  "localhost", "metadata.google.internal", "0.0.0.0/8", "10.0.0.0/8",
  "100.64.0.0/10", "127.0.0.0/8", "169.254.0.0/16", "172.16.0.0/12",
  "192.0.0.0/24", "192.168.0.0/16", "198.18.0.0/15", "224.0.0.0/4",
  "240.0.0.0/4", "::/128", "::1/128", "::/96", "::ffff:0:0/96",
  "fc00::/7", "fe80::/10", "ff00::/8"
]);

const CLEAN_ENV = Object.freeze({
  PATH: "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
  HOME: "/tmp",
  LANG: "C.UTF-8",
  MARCUS_SANDBOX: "ephemeral"
});

const RATE_WINDOWS = new Map();

/** Per-process backstop only; a shared worker must also enforce distributed quota. */
export function consumeSandboxRateLimit(owner, { now = Date.now(), limit = 3, windowMs = 60_000 } = {}) {
  const key = String(owner || "unknown");
  const recent = (RATE_WINDOWS.get(key) || []).filter((at) => now - at < windowMs);
  if (recent.length >= limit) {
    RATE_WINDOWS.set(key, recent);
    return false;
  }
  recent.push(now);
  RATE_WINDOWS.set(key, recent);
  if (RATE_WINDOWS.size > 500) {
    for (const [candidate, hits] of RATE_WINDOWS) {
      if (!hits.some((at) => now - at < windowMs)) RATE_WINDOWS.delete(candidate);
    }
  }
  return true;
}

function problem(message, status, code) {
  return Object.assign(new Error(message), { status, code });
}

export function sandboxProviderStatus(env = process.env) {
  const selection = providerSelection(env);
  const provider = selection.provider || "unknown";
  if (selection.error) {
    return {
      ok: true,
      provider,
      configured: false,
      status: selection.error.code === "PROVIDER_CONFIG_CONFLICT" ? "configuration_error" : "unsupported_provider",
      errorCode: selection.error.code,
      mode: "ephemeral_per_run",
      liveVerified: false,
      note: selection.error.message
    };
  }
  let runtimeStatus;
  if (provider === "docker") runtimeStatus = new DockerTerminalAdapter({ env }).status();
  else if (provider === "daytona") runtimeStatus = new DaytonaTerminalAdapter({ env }).status();
  else {
    return {
      ok: true,
      provider,
      configured: false,
      status: "unsupported_provider",
      mode: "ephemeral_per_run",
      liveVerified: false,
      note: "Supported sandbox providers are docker and daytona."
    };
  }
  const configured = runtimeStatus.configured === true;
  return {
    ok: true,
    provider,
    configured,
    status: configured ? "configured_unverified" : runtimeStatus.status === "unsupported_provider" ? "unsupported_provider" : "setup_required",
    mode: "ephemeral_per_run",
    liveVerified: false,
    capabilities: ["linux_terminal", "ephemeral_files", "network_isolation", "package_install"],
    limits: {
      maxCommandChars: SANDBOX_MAX_COMMAND_CHARS,
      maxTimeoutMs: SANDBOX_MAX_TIMEOUT_MS,
      maxInstallTimeoutMs: SANDBOX_MAX_INSTALL_TIMEOUT_MS,
      maxPipPackages: SANDBOX_MAX_PIP_PACKAGES,
      maxNpmPackages: SANDBOX_MAX_NPM_PACKAGES,
      maxStdoutChars: 12_000,
      maxStderrChars: 4_000
    },
    network: {
      publicInternetAllowedByPolicy: false,
      installNetwork: "Network is enabled only for runs that request pip/npm packages (approval-gated, default registries only); it stays off otherwise.",
      networkBlockAllConfigured: configured && runtimeStatus.networkBlockAllConfigured === true,
      providerEnforcementVerified: false
    },
    maintenance: runtimeStatus.maintenance || null,
    note: "Static configuration is not a live daemon, isolation, egress, execution, output-stream, or cleanup proof."
  };
}

function parsePackageList(value, { label, max, pattern }) {
  if (value === undefined || value === null) return [];
  if (!Array.isArray(value)) {
    throw problem(`${label}Packages must be an array of package names.`, 400, "INVALID_PACKAGES");
  }
  const out = [];
  for (const raw of value) {
    const name = String(raw ?? "").trim();
    if (!name) continue;
    if (name.length > 120 || !pattern.test(name)) {
      throw problem(`Invalid ${label} package spec: ${name.slice(0, 60)}. Use a plain registry package name such as "requests" or "lodash" (no URLs).`, 400, "INVALID_PACKAGES");
    }
    if (!out.includes(name)) out.push(name);
  }
  if (out.length > max) {
    throw problem(`At most ${max} ${label} packages per sandbox run.`, 400, "INVALID_PACKAGES");
  }
  return out;
}

export function validateTerminalRequest(body = {}) {
  const command = String(body.command ?? "").trim();
  if (!command) throw problem("Enter a terminal command.", 400, "INVALID_COMMAND");
  if (command.length > SANDBOX_MAX_COMMAND_CHARS) {
    throw problem(`Keep the command under ${SANDBOX_MAX_COMMAND_CHARS} characters.`, 400, "INVALID_COMMAND");
  }
  if (/\u0000/.test(command)) throw problem("NUL characters are not allowed.", 400, "INVALID_COMMAND");

  const pipPackages = parsePackageList(body.pipPackages, { label: "pip", max: SANDBOX_MAX_PIP_PACKAGES, pattern: PIP_PACKAGE_RE });
  const npmPackages = parsePackageList(body.npmPackages, { label: "npm", max: SANDBOX_MAX_NPM_PACKAGES, pattern: NPM_PACKAGE_RE });
  const hasInstall = pipPackages.length > 0 || npmPackages.length > 0;
  const timeoutCap = hasInstall ? SANDBOX_MAX_INSTALL_TIMEOUT_MS : SANDBOX_MAX_TIMEOUT_MS;

  const rawTimeout = body.timeoutMs;
  const timeoutMs = rawTimeout === undefined || rawTimeout === null || rawTimeout === ""
    ? SANDBOX_DEFAULT_TIMEOUT_MS
    : Number(rawTimeout);
  if (!Number.isInteger(timeoutMs) || timeoutMs < 1_000 || timeoutMs > timeoutCap) {
    throw problem(`timeoutMs must be an integer from 1000 to ${timeoutCap}.`, 400, "INVALID_TIMEOUT");
  }
  if (body.confirm !== SANDBOX_CONFIRMATION) {
    throw problem("Explicit sandbox confirmation is required.", 400, "CONFIRMATION_REQUIRED");
  }
  return { command, timeoutMs, pipPackages, npmPackages };
}

function shellQuote(value) {
  return `'${String(value).replace(/'/g, `'"'"'`)}'`;
}

export function buildTerminalCommand(command, { pipPackages = [], npmPackages = [] } = {}) {
  const script = [];
  if (pipPackages.length) {
    script.push(`export PYTHONPATH="/tmp/marcus-pylib\${PYTHONPATH:+:$PYTHONPATH}"`);
    script.push(`python3 -m pip install --quiet --no-cache-dir --target /tmp/marcus-pylib ${pipPackages.map(shellQuote).join(" ")} || { echo "[Marcus] pip install failed. The sandbox image needs python3 with pip (try JARVIS_DOCKER_IMAGE=python:3.12-slim)." >&2; exit 86; }`);
  }
  if (npmPackages.length) {
    script.push(`export NODE_PATH="/tmp/marcus-app/node_modules\${NODE_PATH:+:$NODE_PATH}"`);
    script.push(`mkdir -p /tmp/marcus-app && npm install --prefix /tmp/marcus-app --no-audit --no-fund ${npmPackages.map(shellQuote).join(" ")} || { echo "[Marcus] npm install failed. The sandbox image needs node with npm (try JARVIS_DOCKER_IMAGE=node:22-slim)." >&2; exit 86; }`);
  }
  script.push(command);
  const inner = script.join("\n");
  const environment = Object.entries(CLEAN_ENV)
    .map(([key, value]) => shellQuote(`${key}=${value}`))
    .join(" ");
  return [
    "set +e",
    `env -i ${environment} /bin/bash --noprofile --norc -c ${shellQuote(inner)} > >(head -c 11900; if IFS= read -r -N 1 marcus_extra; then printf '\\n[Output truncated by Marcus]'; cat >/dev/null; fi) 2> >(head -c 3900 >&2; if IFS= read -r -N 1 marcus_extra; then printf '\\n[Output truncated by Marcus]' >&2; cat >/dev/null; fi)`,
    "code=$?",
    "wait",
    "exit \"$code\""
  ].join("; ");
}

function clipped(value, limit) {
  const text = String(value ?? "");
  if (text.length <= limit) return text;
  const marker = "\n[Output truncated by Marcus]";
  return text.slice(0, Math.max(0, limit - marker.length)) + marker;
}

function outputCollector(limit, onLimit) {
  let size = 0;
  let text = "";
  let truncated = false;
  const collect = (chunk) => {
    const value = String(chunk ?? "");
    size += value.length;
    const remaining = Math.max(0, limit - text.length);
    if (remaining > 0) text += value.slice(0, remaining);
    if (size > limit) {
      truncated = true;
      onLimit();
      throw Object.assign(new Error("Sandbox output limit exceeded"), { code: "SANDBOX_OUTPUT_LIMIT" });
    }
  };
  collect.value = () => truncated ? clipped(text + "\n[Output truncated by Marcus]", limit) : text;
  return collect;
}

function commandReceipt(result) {
  const exitCode = Number.isInteger(result?.exitCode) ? result.exitCode : null;
  const ok = exitCode === 0;
  return {
    ok,
    exitCode,
    stdout: clipped(result?.stdout, 12_000),
    stderr: clipped(result?.stderr, 4_000),
    errorKind: ok ? null : "command",
    error: ok ? null : `Command exited with code ${exitCode ?? "unknown"}.`
  };
}

/**
 * Run one explicit command in a fresh Docker container or Daytona sandbox.
 * No host shell, host files, Brain environment, or caller environment map is
 * used. Runtime is injectable for offline lifecycle tests.
 */
export async function runEphemeralTerminal({
  body,
  owner,
  env = process.env,
  runtime = null,
  loadRuntime = null,
  now = Date.now()
} = {}) {
  let scopedOwner;
  try {
    scopedOwner = normalizeOwner(owner);
  } catch (error) {
    throw problem("An authenticated device or user owner is required.", 401, "UNAUTHORIZED");
  }
  const { command, timeoutMs, pipPackages, npmPackages } = validateTerminalRequest(body);
  const hasInstall = pipPackages.length > 0 || npmPackages.length > 0;
  const network = hasInstall ? "bridge" : "none";
  const status = sandboxProviderStatus(env);
  if (!status.configured) {
    throw problem(
      "Sandbox provider is not configured. Use an explicit dedicated Docker worker opt-in or configure Daytona on the Brain server.",
      503,
      "SANDBOX_SETUP_REQUIRED"
    );
  }
  if (!consumeSandboxRateLimit(scopedOwner, { now })) {
    throw problem("Sandbox rate limit reached. Try again in a minute.", 429, "SANDBOX_RATE_LIMITED");
  }

  const selectedRuntime = runtime || (loadRuntime ? await loadRuntime(env) : createSandboxRuntime({ env }));
  if (!selectedRuntime || ["create", "run", "destroy"].some((method) => typeof selectedRuntime[method] !== "function")) {
    throw problem("Sandbox runtime is invalid.", 500, "INVALID_SANDBOX_CONFIG");
  }

  const wrapped = buildTerminalCommand(command, { pipPackages, npmPackages });
  const session = { id: crypto.randomUUID(), owner: scopedOwner, ttlMs: Math.min(200_000, timeoutMs + 60_000) };
  const startedAt = Date.now();
  let handle = null;
  const receipt = {
    ok: false,
    provider: status.provider,
    mode: "ephemeral_per_run",
    network: network === "bridge" ? "install_enabled" : "none",
    pipPackages,
    npmPackages,
    exitCode: null,
    stdout: "",
    stderr: "",
    durationMs: 0,
    cleanup: "unconfirmed",
    errorKind: "provider",
    error: "Sandbox provider could not complete the request."
  };
  let outputLimited = false;
  const guardStdout = outputCollector(12_000, () => { outputLimited = true; });
  const guardStderr = outputCollector(4_000, () => { outputLimited = true; });

  try {
    handle = await selectedRuntime.create({ session, command: wrapped, timeoutMs, network });
    if (!handle) throw problem("Sandbox provider returned an invalid handle.", 502, "INVALID_PROVIDER_RECEIPT");
    receipt.cleanup = "running";
    const result = await selectedRuntime.run({
      handle,
      command: wrapped,
      timeoutMs,
      env: { ...CLEAN_ENV },
      onStdout: guardStdout,
      onStderr: guardStderr
    });
    Object.assign(receipt, commandReceipt(result));
  } catch (error) {
    if (outputLimited) {
      receipt.ok = false;
      receipt.errorKind = "output_limit";
      receipt.error = "Sandbox output limit exceeded; the run was stopped.";
    } else if (Number.isInteger(error?.exitCode)) {
      Object.assign(receipt, commandReceipt(error));
    } else if (error?.name === "TimeoutError" || ["TIMEOUT", "DOCKER_TIMEOUT"].includes(error?.code)) {
      receipt.ok = false;
      receipt.errorKind = "timeout";
      receipt.error = handle ? "Sandbox command timed out; cleanup status is reported below." : "Sandbox provider creation timed out.";
    } else {
      receipt.ok = false;
      receipt.errorKind = "provider";
      receipt.error = "Sandbox provider could not complete the request.";
    }
  } finally {
    receipt.durationMs = Date.now() - startedAt;
    receipt.stdout = guardStdout.value() || clipped(receipt.stdout, 12_000);
    receipt.stderr = guardStderr.value() || clipped(receipt.stderr, 4_000);
    if (handle) {
      try {
        const killed = await selectedRuntime.destroy({ handle });
        receipt.cleanup = killed ? "destroyed" : "already_absent";
      } catch {
        receipt.cleanup = "unconfirmed";
      }
      if (!["destroyed", "already_absent"].includes(receipt.cleanup)) {
        receipt.ok = false;
        receipt.errorKind = receipt.errorKind === "provider" ? "provider" : "cleanup";
        receipt.error = receipt.errorKind === "provider"
          ? "Sandbox provider request and cleanup could not be confirmed."
          : "Sandbox cleanup could not be confirmed.";
      }
    }
  }

  return receipt;
}
