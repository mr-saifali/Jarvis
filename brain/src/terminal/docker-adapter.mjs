import { DockerEngine } from "../sandbox/docker-engine.mjs";
import { fingerprint, TerminalError } from "./contracts.mjs";
import { DOCKER_SANDBOX_LIMITS, guestEnvList, TERMINAL_GUEST_ENV, validImageReference } from "./guest.mjs";

const PURPOSE = "marcus-persistent-terminal";
const LABEL_PURPOSE = "dev.jarvis.purpose";
const LABEL_SESSION = "dev.jarvis.session-id";
const LABEL_OWNER = "dev.jarvis.owner-sha256";

export function dockerSocketPath(env = process.env) {
  const direct = String(env.JARVIS_DOCKER_SOCKET || "").trim();
  const host = String(env.DOCKER_HOST || "").trim();
  const value = direct || host || "unix:///var/run/docker.sock";
  // Never pass a TCP/SSH Docker host to node:http as a Unix socket path.
  // Only an absolute local pathname or an explicit unix:// URL is accepted.
  // Parse only the selected source so an unused DOCKER_HOST cannot invalidate
  // an explicit JARVIS_DOCKER_SOCKET (and vice versa).
  const socketPath = value.startsWith("unix://")
    ? value.slice(7)
    : value.startsWith("/") && !value.includes("://")
      ? value
      : "";
  if (!socketPath.startsWith("/") || socketPath.includes("\u0000") || socketPath.length > 4096 || socketPath.includes("\\")) {
    throw new TerminalError("INVALID_DOCKER_CONFIG", "Use an absolute Unix Docker socket via JARVIS_DOCKER_SOCKET or DOCKER_HOST=unix://...; TCP Docker is disabled.", 500);
  }
  return socketPath;
}

export function dockerImage(env = process.env) {
  const image = String(env.JARVIS_DOCKER_IMAGE || "debian:bookworm-slim").trim();
  if (!validImageReference(image)) {
    throw new TerminalError("INVALID_DOCKER_CONFIG", "JARVIS_DOCKER_IMAGE is invalid.", 500);
  }
  return image;
}

export function dockerLabels(session, purpose = PURPOSE) {
  return {
    [LABEL_PURPOSE]: purpose,
    [LABEL_SESSION]: String(session.id),
    [LABEL_OWNER]: fingerprint([String(session.owner || "")])
  };
}

export function dockerContainerConfig(session, { image, command = null, purpose = PURPOSE, networkMode = "none" } = {}) {
  const persistent = command === null;
  const env = { ...TERMINAL_GUEST_ENV, MARCUS_SANDBOX: persistent ? "persistent_session" : "ephemeral" };
  return {
    Image: image,
    Entrypoint: ["/bin/bash"],
    Cmd: persistent ? ["--noprofile", "--norc", "-i"] : ["--noprofile", "--norc", "-c", command],
    Env: guestEnvList(env),
    WorkingDir: "/tmp",
    User: "65534:65534",
    AttachStdin: persistent,
    AttachStdout: true,
    AttachStderr: true,
    Tty: persistent,
    OpenStdin: persistent,
    // Reconnect must not make the first detached client close guest stdin.
    StdinOnce: false,
    Labels: dockerLabels(session, purpose),
    HostConfig: {
      NetworkMode: networkMode === "bridge" ? "bridge" : "none",
      ReadonlyRootfs: true,
      CapDrop: ["ALL"],
      SecurityOpt: ["no-new-privileges:true"],
      Memory: DOCKER_SANDBOX_LIMITS.memoryBytes,
      MemorySwap: DOCKER_SANDBOX_LIMITS.memoryBytes,
      NanoCpus: DOCKER_SANDBOX_LIMITS.nanoCpus,
      PidsLimit: DOCKER_SANDBOX_LIMITS.pidsLimit,
      Tmpfs: { "/tmp": `rw,nosuid,size=${DOCKER_SANDBOX_LIMITS.tmpfsBytes}` },
      Init: false,
      AutoRemove: false
    }
  };
}

function validContainerId(value) {
  return typeof value === "string" && /^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$/.test(value);
}

function asTerminalError(error, code, message, status = 502) {
  return error instanceof TerminalError ? error : new TerminalError(code, message, status);
}

/** Docker Engine persistent Bash PTY adapter; no host shell or Docker CLI. */
export class DockerTerminalAdapter {
  constructor({ env = process.env, engine = null } = {}) {
    this.env = env;
    this.engine = engine;
    this.connections = new Map();
  }

  config() {
    if (this.env.JARVIS_DOCKER_ALLOW_SANDBOX !== "true") {
      throw new TerminalError("TERMINAL_SETUP_REQUIRED", "Docker sandbox is disabled. Enable it only on a dedicated worker with JARVIS_DOCKER_ALLOW_SANDBOX=true.", 503);
    }
    const socketPath = dockerSocketPath(this.env);
    const image = dockerImage(this.env);
    if (!this.engine) this.engine = new DockerEngine({ socketPath });
    return { socketPath, image };
  }

  status() {
    try {
      const { socketPath, image } = this.config();
      return {
        ok: true,
        provider: "docker",
        configured: true,
        status: "configured_unverified",
        mode: "persistent_session",
        liveVerified: false,
        networkBlockAllConfigured: true,
        socketConfigured: Boolean(socketPath),
        imageConfigured: Boolean(image),
        capabilities: ["bash_pty", "continuous_stdin", "session_lifetime_files", "reconnect", "resize"],
        note: "Configuration is not proof of daemon reachability, container isolation, PTY reconnect, egress blocking, persistence, or cleanup."
      };
    } catch (error) {
      return {
        ok: true,
        provider: "docker",
        configured: false,
        status: "setup_required",
        mode: "persistent_session",
        liveVerified: false,
        errorCode: error instanceof TerminalError ? error.code : "INVALID_DOCKER_CONFIG",
        note: "Docker setup is invalid or incomplete; no live verification has run."
      };
    }
  }

  async preflight() {
    this.config();
    return this.status();
  }

  labelsFor(session) {
    return dockerLabels(session);
  }

  assertLabels(actual, session) {
    const expected = this.labelsFor(session);
    if (!actual || !Object.entries(expected).every(([key, value]) => actual[key] === value)) {
      throw new TerminalError("PROVIDER_SESSION_MISMATCH", "Docker container ownership labels do not match.", 409);
    }
  }

  decoderCallback(onOutput) {
    const decoder = new TextDecoder();
    return (bytes) => {
      const text = decoder.decode(bytes, { stream: true });
      return text ? onOutput(text) : undefined;
    };
  }

  async create({ session, onOutput }) {
    const { image } = this.config();
    let id = null;
    let attachment = null;
    let providerAttempted = false;
    let cleanupStatus = "not_started";
    try {
      const name = `marcus-${session.id}`;
      providerAttempted = true;
      cleanupStatus = "unconfirmed";
      const created = await this.engine.json("POST", `/containers/create?name=${encodeURIComponent(name)}`, dockerContainerConfig(session, { image }));
      id = created.data?.Id;
      if (!validContainerId(id)) throw new TerminalError("INVALID_PROVIDER_RECEIPT", "Docker returned an invalid container ID.", 502);
      // Hold the hijacked transport before starting Bash so early prompt/output
      // cannot be lost. Disconnecting this transport never closes guest stdin
      // because the container is configured with StdinOnce=false.
      attachment = await this.engine.attach(id, { logs: 0, onData: this.decoderCallback(onOutput) });
      await this.engine.json("POST", `/containers/${encodeURIComponent(id)}/start`);
      this.connections.set(session.id, { id, attachment, ownerFingerprint: this.labelsFor(session)[LABEL_OWNER] });
      return { sandboxId: id, pid: 1, processId: null, provider: "docker" };
    } catch (error) {
      if (attachment) await attachment.close().catch(() => {});
      this.connections.delete(session.id);
      if (id) {
        try {
          await this.engine.json("DELETE", `/containers/${encodeURIComponent(id)}?force=true&v=true`);
          cleanupStatus = "destroyed";
        } catch (cleanupError) {
          cleanupStatus = cleanupError?.status === 404 ? "already_absent" : "unconfirmed";
        }
      }
      const failure = asTerminalError(error, "TERMINAL_CREATE_FAILED", "Docker terminal creation failed; cleanup is not assumed.");
      failure.providerAttempted = providerAttempted;
      failure.providerReceipt = id ? { sandboxId: id, pid: 1, processId: null, provider: "docker" } : null;
      failure.cleanupStatus = cleanupStatus;
      throw failure;
    }
  }

  async connect({ session, onOutput, force = false }) {
    const existing = this.connections.get(session.id);
    if (existing && existing.ownerFingerprint !== this.labelsFor(session)[LABEL_OWNER]) {
      throw new TerminalError("PROVIDER_SESSION_MISMATCH", "Cached Docker connection belongs to a different owner.", 409);
    }
    if (existing && !force) return { sandboxId: existing.id, pid: 1, processId: null, provider: "docker" };
    if (existing) {
      await existing.attachment.close().catch(() => {});
      this.connections.delete(session.id);
    }
    if (!validContainerId(session.sandboxId)) {
      throw new TerminalError("PROVIDER_SESSION_MISSING", "No Docker container is available to reconnect.", 409);
    }
    try {
      this.config();
      const inspected = await this.engine.json("GET", `/containers/${encodeURIComponent(session.sandboxId)}/json`);
      this.assertLabels(inspected.data?.Config?.Labels, session);
      if (inspected.data?.State?.Running !== true) {
        throw new TerminalError("RECONNECT_FAILED", "Docker container is not running.", 409);
      }
      const attachment = await this.engine.attach(session.sandboxId, { logs: 0, onData: this.decoderCallback(onOutput) });
      this.connections.set(session.id, { id: session.sandboxId, attachment, ownerFingerprint: this.labelsFor(session)[LABEL_OWNER] });
      return { sandboxId: session.sandboxId, pid: 1, processId: null, provider: "docker" };
    } catch (error) {
      throw asTerminalError(error, "RECONNECT_FAILED", "Docker terminal reconnect failed; the session is not confirmed live.");
    }
  }

  hasConnection(sessionId) {
    return this.connections.has(String(sessionId));
  }

  connection(sessionId, session = null) {
    const connection = this.connections.get(String(sessionId));
    if (!connection) throw new TerminalError("RECONNECT_REQUIRED", "Docker PTY transport is not connected.", 409);
    if (session && connection.ownerFingerprint !== this.labelsFor(session)[LABEL_OWNER]) {
      throw new TerminalError("PROVIDER_SESSION_MISMATCH", "Docker connection belongs to a different owner.", 409);
    }
    return connection;
  }

  async sendInput({ session, data }) {
    const connection = this.connection(session.id, session);
    await connection.attachment.write(new TextEncoder().encode(data));
  }

  async resize({ session, cols, rows }) {
    const connection = this.connection(session.id, session);
    if (!Number.isInteger(cols) || cols < 20 || cols > 300 || !Number.isInteger(rows) || rows < 5 || rows > 100) {
      throw new TerminalError("INVALID_PTY_SIZE", "Docker PTY dimensions are invalid.", 400);
    }
    const query = new URLSearchParams({ h: String(rows), w: String(cols) });
    await this.engine.json("POST", `/containers/${encodeURIComponent(connection.id)}/resize?${query}`);
  }

  async findSessionResources(session) {
    this.config();
    const expected = this.labelsFor(session);
    const filters = JSON.stringify({ label: Object.entries(expected).map(([key, value]) => `${key}=${value}`) });
    const listed = await this.engine.json("GET", `/containers/json?all=1&limit=2&filters=${encodeURIComponent(filters)}`);
    if (!Array.isArray(listed.data)) throw new TerminalError("RECOVERY_UNCONFIRMED", "Docker returned an invalid recovery list.", 502);
    const ids = [];
    for (const item of listed.data) {
      this.assertLabels(item?.Labels, session);
      if (!validContainerId(item?.Id)) throw new TerminalError("RECOVERY_AMBIGUOUS", "Docker returned an ambiguous container match.", 502);
      ids.push(item.Id);
    }
    return { status: ids.length === 1 ? "unique" : ids.length === 0 ? "none" : "ambiguous", sandboxIds: ids };
  }

  async destroy({ session }) {
    const connection = this.connections.get(session.id);
    if (connection && connection.ownerFingerprint !== this.labelsFor(session)[LABEL_OWNER]) {
      throw new TerminalError("PROVIDER_SESSION_MISMATCH", "Docker connection belongs to a different owner.", 409);
    }
    this.connections.delete(session.id);
    if (connection) await connection.attachment.close().catch(() => {});
    const id = connection?.id || session.sandboxId;
    if (!validContainerId(id)) return { cleanupStatus: "unconfirmed" };
    try {
      this.config();
      if (!connection) {
        const inspected = await this.engine.json("GET", `/containers/${encodeURIComponent(id)}/json`);
        this.assertLabels(inspected.data?.Config?.Labels, session);
      }
      await this.engine.json("DELETE", `/containers/${encodeURIComponent(id)}?force=true&v=true`);
      return { cleanupStatus: "destroyed" };
    } catch (error) {
      if (error instanceof TerminalError && error.code === "PROVIDER_SESSION_MISMATCH") throw error;
      if (error?.status === 404) return { cleanupStatus: "already_absent" };
      throw new TerminalError("CLEANUP_UNCONFIRMED", "Docker container cleanup could not be confirmed.", 502);
    }
  }

  async disconnectAll() {
    const connections = [...this.connections.values()];
    this.connections.clear();
    await Promise.all(connections.map(({ attachment }) => attachment.close().catch(() => {})));
    return connections.length;
  }
}
