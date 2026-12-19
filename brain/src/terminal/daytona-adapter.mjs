import { fingerprint, TerminalError } from "./contracts.mjs";
import { TERMINAL_GUEST_ENV, validImageReference } from "./guest.mjs";

const PURPOSE = "marcus-persistent-terminal";

function validApiUrl(value) {
  try {
    const url = new URL(String(value || ""));
    const loopback = ["127.0.0.1", "localhost", "::1"].includes(url.hostname);
    if ((url.protocol !== "https:" && !(url.protocol === "http:" && loopback)) ||
        url.username || url.password || url.search || url.hash) return null;
    return url.toString().replace(/\/+$/, "");
  } catch {
    return null;
  }
}

function validResourceId(value) {
  return typeof value === "string" && /^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$/.test(value);
}

function asTerminalError(error, code, message, status = 502) {
  return error instanceof TerminalError ? error : new TerminalError(code, message, status);
}

/**
 * Legacy Daytona 0.190 SDK adapter. The public core at that tag is archived;
 * current Daytona core is private. This adapter never silently selects the
 * managed service and reports its maintenance/live-verification limits.
 */
export class DaytonaTerminalAdapter {
  constructor({ env = process.env, loadSdk = null } = {}) {
    this.env = env;
    this.loadSdk = loadSdk;
    this.clientPromise = null;
    this.connections = new Map();
  }

  config() {
    const apiUrl = validApiUrl(this.env.DAYTONA_API_URL);
    const apiKey = String(this.env.DAYTONA_API_KEY || "").trim();
    const image = String(this.env.JARVIS_DAYTONA_IMAGE || this.env.JARVIS_DOCKER_IMAGE || "debian:bookworm-slim").trim();
    const target = String(this.env.DAYTONA_TARGET || "").trim();
    if (!apiUrl || !apiKey || apiKey.length > 512 || !validImageReference(image) || target.length > 200) {
      throw new TerminalError("TERMINAL_SETUP_REQUIRED", "Daytona requires a valid HTTPS API URL, dashboard-managed API key, image, and optional target.", 503);
    }
    return { apiUrl, apiKey, image, target: target || undefined };
  }

  status() {
    let configured = false;
    let errorCode = null;
    try { this.config(); configured = true; } catch (error) { errorCode = error.code || "TERMINAL_SETUP_REQUIRED"; }
    return {
      ok: true,
      provider: "daytona",
      configured,
      status: configured ? "configured_unverified_legacy" : "setup_required",
      mode: "persistent_session",
      sdkVersion: "0.190.0",
      maintenance: "legacy_oss_core_archived_current_core_private",
      liveVerified: false,
      guestEnvironmentIsolationVerified: false,
      networkBlockAllConfigured: true,
      errorCode,
      capabilities: ["bash_pty", "continuous_stdin", "session_lifetime_files", "reconnect", "resize"],
      note: "Legacy SDK declarations are not live proof. Current Daytona core is private; do not assume managed service is free or open source."
    };
  }

  async sdk() {
    if (!this.clientPromise) {
      this.clientPromise = (async () => {
        const config = this.config();
        const loaded = this.loadSdk ? await this.loadSdk() : await import("@daytona/sdk");
        const Daytona = loaded?.Daytona || loaded?.default?.Daytona || loaded?.default;
        if (typeof Daytona !== "function") {
          throw new TerminalError("TERMINAL_SETUP_REQUIRED", "Daytona SDK 0.190.0 could not be loaded.", 503);
        }
        const client = new Daytona({
          apiKey: config.apiKey,
          apiUrl: config.apiUrl,
          target: config.target,
          otelEnabled: false
        });
        for (const method of ["create", "get", "delete", "list"]) {
          if (typeof client[method] !== "function") {
            throw new TerminalError("INVALID_SANDBOX_CONFIG", "Daytona SDK client is incompatible.", 500);
          }
        }
        return client;
      })().catch((error) => {
        this.clientPromise = null;
        throw asTerminalError(error, "TERMINAL_SETUP_REQUIRED", "Daytona SDK could not be initialized.", 503);
      });
    }
    return this.clientPromise;
  }

  async preflight() {
    this.config();
    await this.sdk();
    return this.status();
  }

  labelsFor(session) {
    return {
      purpose: PURPOSE,
      sessionId: String(session.id),
      ownerFingerprint: fingerprint([String(session.owner || "")])
    };
  }

  assertLabels(sandbox, session) {
    const expected = this.labelsFor(session);
    const actual = sandbox?.labels || {};
    if (!Object.entries(expected).every(([key, value]) => actual[key] === value)) {
      throw new TerminalError("PROVIDER_SESSION_MISMATCH", "Daytona sandbox ownership labels do not match.", 409);
    }
  }

  createParams(session, image, ephemeral = false) {
    const ttlMinutes = Math.max(1, Math.ceil(Number(session.ttlMs || 60_000) / 60_000) + 5);
    return {
      name: `marcus-${session.id}`,
      image,
      envVars: { ...TERMINAL_GUEST_ENV, MARCUS_SANDBOX: ephemeral ? "ephemeral" : "persistent_session" },
      labels: this.labelsFor(session),
      public: false,
      networkBlockAll: true,
      autoStopInterval: ephemeral ? 1 : ttlMinutes,
      autoArchiveInterval: 0,
      // SDK contract: negative disables auto-delete; 0 deletes on stop.
      // Persistent sessions must not disappear merely because their TTL stop
      // fires. Ephemeral runs opt into deletion on stop, but still require an
      // explicit cleanup receipt from this adapter.
      autoDeleteInterval: ephemeral ? 0 : -1,
      ephemeral,
      resources: { cpu: 1, memory: 1, disk: 2 }
    };
  }

  decoderCallback(onOutput) {
    const decoder = new TextDecoder();
    return (bytes) => {
      const text = decoder.decode(bytes, { stream: true });
      return text ? onOutput(text) : undefined;
    };
  }

  async create({ session, onOutput }) {
    let client = null;
    let sandbox = null;
    let handle = null;
    let providerAttempted = false;
    let cleanupStatus = "not_started";
    try {
      const { image } = this.config();
      client = await this.sdk();
      providerAttempted = true;
      cleanupStatus = "unconfirmed";
      sandbox = await client.create(this.createParams(session, image), { timeout: 60 });
      if (!validResourceId(sandbox?.id) || !sandbox.process) {
        throw new TerminalError("INVALID_PROVIDER_RECEIPT", "Daytona returned an invalid sandbox receipt.", 502);
      }
      handle = await sandbox.process.createPty({
        id: String(session.id),
        cwd: "/tmp",
        envs: { ...TERMINAL_GUEST_ENV },
        cols: Number(session.cols),
        rows: Number(session.rows),
        onData: this.decoderCallback(onOutput)
      });
      await handle.waitForConnection();
      const processId = String(handle.sessionId || session.id);
      if (!validResourceId(processId)) throw new TerminalError("INVALID_PROVIDER_RECEIPT", "Daytona returned an invalid PTY ID.", 502);
      this.connections.set(session.id, { sandbox, handle, processId, ownerFingerprint: this.labelsFor(session).ownerFingerprint });
      return { sandboxId: sandbox.id, pid: null, processId, provider: "daytona" };
    } catch (error) {
      if (handle) await handle.disconnect().catch(() => {});
      this.connections.delete(session.id);
      if (sandbox) {
        try { await client.delete(sandbox, 15); cleanupStatus = "destroyed"; } catch { cleanupStatus = "unconfirmed"; }
      }
      const failure = asTerminalError(error, "TERMINAL_CREATE_FAILED", "Daytona terminal creation failed; cleanup is not assumed.");
      failure.providerAttempted = providerAttempted;
      failure.providerReceipt = sandbox?.id ? { sandboxId: sandbox.id, pid: null, processId: null, provider: "daytona" } : null;
      failure.cleanupStatus = cleanupStatus;
      throw failure;
    }
  }

  async connect({ session, onOutput, force = false }) {
    const existing = this.connections.get(session.id);
    if (existing && existing.ownerFingerprint !== this.labelsFor(session).ownerFingerprint) {
      throw new TerminalError("PROVIDER_SESSION_MISMATCH", "Cached Daytona connection belongs to a different owner.", 409);
    }
    if (existing && !force) {
      return { sandboxId: existing.sandbox.id, pid: null, processId: existing.processId, provider: "daytona" };
    }
    if (existing) {
      await existing.handle.disconnect().catch(() => {});
      this.connections.delete(session.id);
    }
    if (!validResourceId(session.sandboxId) || !validResourceId(session.processId)) {
      throw new TerminalError("PROVIDER_SESSION_MISSING", "No Daytona PTY is available to reconnect.", 409);
    }
    try {
      const client = await this.sdk();
      const sandbox = await client.get(session.sandboxId);
      this.assertLabels(sandbox, session);
      if (sandbox.networkBlockAll !== true) {
        throw new TerminalError("NETWORK_POLICY_MISMATCH", "Daytona sandbox network blocking is not confirmed.", 409);
      }
      const handle = await sandbox.process.connectPty(session.processId, { onData: this.decoderCallback(onOutput) });
      await handle.waitForConnection();
      this.connections.set(session.id, { sandbox, handle, processId: session.processId, ownerFingerprint: this.labelsFor(session).ownerFingerprint });
      return { sandboxId: sandbox.id, pid: null, processId: session.processId, provider: "daytona" };
    } catch (error) {
      throw asTerminalError(error, "RECONNECT_FAILED", "Daytona terminal reconnect failed; the session is not confirmed live.");
    }
  }

  hasConnection(sessionId) {
    return this.connections.has(String(sessionId));
  }

  connection(sessionId, session = null) {
    const connection = this.connections.get(String(sessionId));
    if (!connection) throw new TerminalError("RECONNECT_REQUIRED", "Daytona PTY transport is not connected.", 409);
    if (session && connection.ownerFingerprint !== this.labelsFor(session).ownerFingerprint) {
      throw new TerminalError("PROVIDER_SESSION_MISMATCH", "Daytona connection belongs to a different owner.", 409);
    }
    return connection;
  }

  async sendInput({ session, data }) {
    const { handle } = this.connection(session.id, session);
    await handle.sendInput(new TextEncoder().encode(data));
  }

  async resize({ session, cols, rows }) {
    const { handle } = this.connection(session.id, session);
    await handle.resize(cols, rows);
  }

  async findSessionResources(session) {
    const client = await this.sdk();
    const expected = this.labelsFor(session);
    const ids = [];
    for await (const sandbox of client.list({ labels: expected })) {
      this.assertLabels(sandbox, session);
      if (!validResourceId(sandbox?.id)) throw new TerminalError("RECOVERY_AMBIGUOUS", "Daytona returned an ambiguous sandbox match.", 502);
      ids.push(sandbox.id);
      if (ids.length > 1) return { status: "ambiguous", sandboxIds: ids };
    }
    return { status: ids.length === 1 ? "unique" : "none", sandboxIds: ids };
  }

  async destroy({ session }) {
    const connection = this.connections.get(session.id);
    if (connection && connection.ownerFingerprint !== this.labelsFor(session).ownerFingerprint) {
      throw new TerminalError("PROVIDER_SESSION_MISMATCH", "Daytona connection belongs to a different owner.", 409);
    }
    this.connections.delete(session.id);
    if (connection) await connection.handle.disconnect().catch(() => {});
    const id = connection?.sandbox?.id || session.sandboxId;
    if (!validResourceId(id)) return { cleanupStatus: "unconfirmed" };
    try {
      const client = await this.sdk();
      const sandbox = connection?.sandbox || await client.get(id);
      if (!connection) this.assertLabels(sandbox, session);
      await client.delete(sandbox, 15);
      return { cleanupStatus: "destroyed" };
    } catch (error) {
      if (error instanceof TerminalError && error.code === "PROVIDER_SESSION_MISMATCH") throw error;
      if ([404, "404", "NOT_FOUND"].includes(error?.status) || [404, "404"].includes(error?.statusCode) || error?.code === "NOT_FOUND") {
        return { cleanupStatus: "already_absent" };
      }
      throw new TerminalError("CLEANUP_UNCONFIRMED", "Daytona sandbox cleanup could not be confirmed.", 502);
    }
  }

  async disconnectAll() {
    const connections = [...this.connections.values()];
    this.connections.clear();
    await Promise.all(connections.map(({ handle }) => handle.disconnect().catch(() => {})));
    return connections.length;
  }
}
