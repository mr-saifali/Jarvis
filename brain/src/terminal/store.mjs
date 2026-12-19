import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { TerminalError, TERMINAL_LIMITS, terminalProblem } from "./contracts.mjs";

function clone(value) {
  return value === undefined ? undefined : structuredClone(value);
}

function clipUtf8(value, maxBytes) {
  const text = String(value ?? "");
  if (Buffer.byteLength(text, "utf8") <= maxBytes) return { text, bytes: Buffer.byteLength(text, "utf8"), truncated: false };
  let result = "";
  let bytes = 0;
  for (const character of text) {
    const size = Buffer.byteLength(character, "utf8");
    if (bytes + size > maxBytes) return { text: result, bytes, truncated: true };
    result += character;
    bytes += size;
  }
  return { text: result, bytes, truncated: true };
}

/**
 * Store contract used by PersistentTerminalService. Methods are async so a
 * Supabase adapter can replace this local implementation without changing the
 * service. Provider sandbox IDs/PIDs stay in this server-side store and are
 * never included in publicTerminalSession().
 */
export class MemoryTerminalStore {
  constructor({ now = () => Date.now() } = {}) {
    this.now = now;
    this.sessions = new Map();
    this.outputs = new Map();
    this.requests = new Map();
    this.sequences = new Map();
  }

  async _commit() {}

  snapshot() {
    return clone({
      sessions: [...this.sessions.values()],
      outputs: Object.fromEntries([...this.outputs].map(([id, chunks]) => [id, chunks])),
      requests: [...this.requests.values()],
      sequences: Object.fromEntries(this.sequences)
    });
  }

  restore(snapshot = {}) {
    this.sessions = new Map((snapshot.sessions || []).map((session) => [session.id, clone(session)]));
    this.outputs = new Map(Object.entries(snapshot.outputs || {}).map(([id, chunks]) => [id, clone(chunks)]));
    this.requests = new Map((snapshot.requests || []).map((request) => [this.requestKey(request), clone(request)]));
    this.sequences = new Map(Object.entries(snapshot.sequences || {}).map(([id, sequence]) => [id, Number(sequence)]));
  }

  requestKey({ owner, operation, sessionId = "", key }) {
    return JSON.stringify([owner, operation, sessionId, key]);
  }

  async createSession(session) {
    if (this.sessions.has(session.id)) terminalProblem("SESSION_CONFLICT", "Terminal session ID conflict.", 409);
    this.sessions.set(session.id, clone(session));
    this.outputs.set(session.id, []);
    this.sequences.set(session.id, 0);
    try {
      await this._commit();
    } catch (error) {
      this.sessions.delete(session.id);
      this.outputs.delete(session.id);
      this.sequences.delete(session.id);
      throw error;
    }
    return clone(session);
  }

  async getSession(id) {
    return clone(this.sessions.get(id) || null);
  }

  async listSessions({ owner = null, limit = TERMINAL_LIMITS.maxSessionsListed } = {}) {
    const cleanLimit = Math.max(1, Math.min(
      TERMINAL_LIMITS.maxSessionsListed,
      Number(limit) || TERMINAL_LIMITS.maxSessionsListed
    ));
    const sessions = [...this.sessions.values()]
      .filter((session) => !owner || session.owner === owner)
      .sort((a, b) => String(b.createdAt).localeCompare(String(a.createdAt)))
      .slice(0, cleanLimit);
    return clone(sessions);
  }

  async listAllSessions() {
    // Internal recovery only; public listSessions remains owner-scoped/bounded.
    return clone([...this.sessions.values()]);
  }

  async getOutputCursor(sessionId) {
    return Number(this.sequences.get(sessionId) || 0);
  }

  async recoverPendingRequests() {
    let recovered = 0;
    for (const [key, record] of this.requests) {
      if (!record.pending) continue;
      this.requests.set(key, {
        ...record,
        pending: false,
        response: {
          ok: false,
          status: 502,
          code: "REQUEST_OUTCOME_UNCONFIRMED",
          error: "The worker restarted before recording this request outcome. Do not retry it automatically; inspect session and provider state."
        }
      });
      recovered += 1;
    }
    if (recovered) await this._commit();
    return recovered;
  }

  async updateSession(id, patch, expectedStatus = null) {
    const current = this.sessions.get(id);
    if (!current || (expectedStatus && current.status !== expectedStatus)) return null;
    const updated = {
      ...current,
      ...clone(patch),
      id: current.id,
      owner: current.owner,
      createdAt: current.createdAt,
      updatedAt: patch.updatedAt || new Date(this.now()).toISOString()
    };
    this.sessions.set(id, updated);
    await this._commit();
    return clone(updated);
  }

  async listActiveSessions() {
    const active = new Set(["creating", "active", "reconnecting", "reconnect_required", "destroying", "output_limited", "output_error", "cleanup_unconfirmed"]);
    return clone([...this.sessions.values()].filter((session) =>
      !["destroyed", "already_absent"].includes(session.cleanupStatus) &&
      (active.has(session.status) || ["unconfirmed", "running"].includes(session.cleanupStatus))
    ));
  }

  async activeCount(owner = null) {
    const sessions = await this.listActiveSessions();
    return sessions.filter((session) => !owner || session.owner === owner).length;
  }

  async appendOutput(sessionId, value, {
    maxBytes = TERMINAL_LIMITS.maxOutputBytesPerSession,
    maxChunkBytes = TERMINAL_LIMITS.maxOutputChunkBytes
  } = {}) {
    const session = this.sessions.get(sessionId);
    if (!session) throw new TerminalError("SESSION_NOT_FOUND", "Terminal session was not found.", 404);
    if (["destroyed", "failed"].includes(session.status) || ["destroyed", "already_absent"].includes(session.cleanupStatus)) {
      return { acceptedBytes: 0, truncated: false, closed: true, seq: null };
    }
    const remaining = Math.max(0, maxBytes - Number(session.outputBytes || 0));
    const clipped = clipUtf8(value, Math.min(remaining, maxChunkBytes));
    const truncated = clipped.truncated || Buffer.byteLength(String(value ?? ""), "utf8") > clipped.bytes || remaining <= 0;
    if (clipped.bytes > 0) {
      const seq = Number(this.sequences.get(sessionId) || 0) + 1;
      this.sequences.set(sessionId, seq);
      const chunk = {
        seq,
        data: clipped.text,
        byteLength: clipped.bytes,
        createdAt: new Date(this.now()).toISOString()
      };
      const chunks = this.outputs.get(sessionId) || [];
      chunks.push(chunk);
      this.outputs.set(sessionId, chunks);
      session.outputBytes = Number(session.outputBytes || 0) + clipped.bytes;
      session.outputTruncated = session.outputTruncated === true || truncated;
      session.updatedAt = new Date(this.now()).toISOString();
      this.sessions.set(sessionId, session);
      await this._commit();
      return { acceptedBytes: clipped.bytes, truncated, closed: false, seq };
    }
    if (truncated) {
      session.outputTruncated = true;
      session.updatedAt = new Date(this.now()).toISOString();
      this.sessions.set(sessionId, session);
      await this._commit();
    }
    return { acceptedBytes: 0, truncated, closed: false, seq: null };
  }

  async listOutput(sessionId, { after = 0, limit = TERMINAL_LIMITS.maxPollChunks, maxBytes = TERMINAL_LIMITS.maxPollBytes } = {}) {
    const chunks = this.outputs.get(sessionId) || [];
    const cursor = Number.isInteger(after) && after >= 0 ? after : 0;
    const maxChunks = Math.max(1, Math.min(TERMINAL_LIMITS.maxPollChunks, Number(limit) || TERMINAL_LIMITS.maxPollChunks));
    const selected = [];
    let bytes = 0;
    let truncated = false;
    let nextAfter = cursor;
    for (const chunk of chunks) {
      if (chunk.seq <= cursor) continue;
      if (selected.length >= maxChunks || bytes + chunk.byteLength > maxBytes) {
        truncated = true;
        break;
      }
      selected.push(clone(chunk));
      bytes += chunk.byteLength;
      nextAfter = chunk.seq;
    }
    const hasMore = chunks.some((chunk) => chunk.seq > nextAfter);
    return { chunks: selected, nextAfter, hasMore, truncated: truncated || hasMore, bytes };
  }

  async getRequest({ owner, operation, sessionId = "", key }) {
    return clone(this.requests.get(this.requestKey({ owner, operation, sessionId, key })) || null);
  }

  async reserveRequest({ owner, operation, sessionId = "", key, fingerprint }) {
    const mapKey = this.requestKey({ owner, operation, sessionId, key });
    if (this.requests.has(mapKey)) return null;
    const record = {
      owner,
      operation,
      sessionId,
      key,
      fingerprint,
      pending: true,
      response: {
        ok: false,
        code: "REQUEST_IN_FLIGHT",
        error: "The same idempotency key is already being processed; no retry was sent."
      },
      createdAt: new Date(this.now()).toISOString()
    };
    // Set before the first await so two local callers cannot both reserve.
    this.requests.set(mapKey, record);
    try {
      await this._commit();
    } catch (error) {
      if (this.requests.get(mapKey) === record) this.requests.delete(mapKey);
      throw error;
    }
    return clone(record);
  }

  async putRequest({ owner, operation, sessionId = "", key, fingerprint, response, pending = false }) {
    const record = {
      owner,
      operation,
      sessionId,
      key,
      fingerprint,
      pending,
      response: clone(response),
      createdAt: new Date(this.now()).toISOString()
    };
    this.requests.set(this.requestKey(record), record);
    await this._commit();
    return clone(record);
  }
}

/**
 * Development/worker-local persistence. The file is chmod 0600 and must live
 * outside Git. Production should use the reviewed Supabase adapter instead;
 * this JSON store is not encrypted and is not a multi-worker coordination
 * mechanism.
 */
export class JsonTerminalStore extends MemoryTerminalStore {
  constructor(filePath, options = {}) {
    super(options);
    if (!filePath) throw new Error("A terminal state file path is required.");
    this.filePath = path.resolve(filePath);
    this.commitChain = Promise.resolve();
    this.ready = this._load();
  }

  async _load() {
    try {
      const raw = await fs.promises.readFile(this.filePath, "utf8");
      this.restore(JSON.parse(raw));
    } catch (error) {
      if (error?.code !== "ENOENT") throw new Error("Terminal state file could not be loaded.");
    }
  }

  async _commit() {
    await this.ready;
    // Serialize local writers and use unique temporary names. This is still a
    // single-process store, not a multi-replica lock or transaction system.
    const write = this.commitChain.catch(() => {}).then(async () => {
      await fs.promises.mkdir(path.dirname(this.filePath), { recursive: true, mode: 0o700 });
      const temporary = `${this.filePath}.${process.pid}.${crypto.randomUUID()}.tmp`;
      try {
        await fs.promises.writeFile(temporary, JSON.stringify(this.snapshot()), { mode: 0o600 });
        await fs.promises.rename(temporary, this.filePath);
      } finally {
        await fs.promises.rm(temporary, { force: true }).catch(() => {});
      }
    });
    this.commitChain = write;
    return write;
  }

  async whenReady() {
    await this.ready;
    return this;
  }
}
