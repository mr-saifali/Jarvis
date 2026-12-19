import crypto from "node:crypto";
import {
  TERMINAL_CONFIRM,
  TERMINAL_LIMITS,
  TerminalError,
  fingerprint,
  normalizeIdempotencyKey,
  normalizeName,
  normalizeOwner,
  normalizeSessionId,
  publicTerminalSession,
  requireConfirmation,
  SlidingWindowRateLimiter,
  terminalProblem,
  validatePtySize,
  validateSessionTimes,
  validateTerminalInput
} from "./contracts.mjs";
import { MemoryTerminalStore } from "./store.mjs";

const INPUT_STATUSES = new Set(["active", "reconnecting", "reconnect_required"]);
const CONFIRMED_CLEANUP = new Set(["destroyed", "already_absent"]);

function cleanupValue(value) {
  return ["destroyed", "already_absent", "unconfirmed", "running"].includes(value) ? value : "unconfirmed";
}

function errorCode(error, fallback = "TERMINAL_PROVIDER_ERROR") {
  return error instanceof TerminalError ? error.code : fallback;
}

function errorMessage(error, fallback) {
  return error instanceof TerminalError ? error.message : fallback;
}

/**
 * Owner-scoped persistent PTY orchestration. The adapter owns runtime handles;
 * this service owns authorization, validation, quotas, idempotency, output
 * bounds, expiry, and truthful receipts. No host shell is exposed here.
 */
export class PersistentTerminalService {
  constructor({
    adapter,
    store = null,
    now = () => Date.now(),
    idGenerator = () => crypto.randomUUID(),
    limits = {}
  } = {}) {
    if (!adapter) throw new Error("A terminal adapter is required.");
    this.adapter = adapter;
    this.now = now;
    this.idGenerator = idGenerator;
    this.limits = { ...TERMINAL_LIMITS, ...limits };
    for (const key of [
      "maxOutputBytesPerSession", "maxOutputChunkBytes", "maxPollBytes", "maxPollChunks",
      "maxActivePerOwner", "maxActiveGlobal", "createRatePerMinute", "inputRatePerMinute", "maxSessionsListed"
    ]) {
      if (!Number.isSafeInteger(this.limits[key]) || this.limits[key] < 1) {
        throw new Error(`Terminal limit ${key} must be a positive safe integer.`);
      }
    }
    if (this.limits.maxOutputChunkBytes > this.limits.maxOutputBytesPerSession ||
        this.limits.maxPollBytes < this.limits.maxOutputChunkBytes) {
      throw new Error("Terminal output chunk/poll/byte limits are inconsistent; cursors could stall.");
    }
    this.store = store || new MemoryTerminalStore({ now });
    this.rateLimiter = new SlidingWindowRateLimiter();
    this.inflight = new Map();
    this.outputChains = new Map();
    this.sessionChains = new Map();
    this.background = new Set();
    this.createLock = Promise.resolve();
    this.sweeper = null;
  }

  iso() {
    return new Date(this.now()).toISOString();
  }

  schedule(promise) {
    const tracked = Promise.resolve(promise).catch(() => {});
    this.background.add(tracked);
    tracked.then(() => this.background.delete(tracked), () => this.background.delete(tracked));
    return tracked;
  }

  enqueueSession(sessionId, work) {
    const previous = this.sessionChains.get(sessionId) || Promise.resolve();
    // Continue after a rejected predecessor only after the next operation
    // re-reads and revalidates session state. This also lets expiry cleanup run
    // behind the rejected input that scheduled it instead of deadlocking.
    const chain = previous.catch(() => {}).then(work);
    this.sessionChains.set(sessionId, chain);
    const clean = () => { if (this.sessionChains.get(sessionId) === chain) this.sessionChains.delete(sessionId); };
    chain.then(clean, clean);
    return chain;
  }

  async markOutputGap(sessionId) {
    const current = await this.store.getSession(sessionId);
    if (!current) return null;
    const cursor = await this.store.getOutputCursor(sessionId);
    const count = Number(current.outputGapCount || 0) + 1;
    return this.store.updateSession(sessionId, {
      outputGapCount: count,
      // Keep the first cursor so later gaps cannot erase the earliest loss
      // boundary. outputGapCount records that more than one gap occurred.
      outputGapAfter: count === 1 ? cursor : current.outputGapAfter
    });
  }

  async flush() {
    // Output callbacks can schedule safety cleanup, so drain all queues until
    // stable. The bound prevents a faulty adapter from keeping tests/workers
    // in an endless flush loop.
    for (let index = 0; index < 8; index += 1) {
      await Promise.all([...this.outputChains.values()]);
      await Promise.all([...this.sessionChains.values()].map((promise) => promise.catch(() => {})));
      await Promise.all([...this.background]);
      if (!this.outputChains.size && !this.sessionChains.size && !this.background.size) return;
    }
  }

  async ownedSession(owner, sessionId) {
    const session = await this.store.getSession(sessionId);
    // Use the same not-found response for missing and cross-owner IDs so the
    // API does not provide an ownership oracle.
    if (!session || session.owner !== owner) {
      terminalProblem("SESSION_NOT_FOUND", "Terminal session was not found for this owner.", 404);
    }
    return session;
  }

  replay(record, print) {
    if (!record) terminalProblem("REQUEST_OUTCOME_UNCONFIRMED", "The terminal request outcome is unconfirmed.", 502);
    if (record.fingerprint !== print) {
      terminalProblem("IDEMPOTENCY_CONFLICT", "This idempotency key was already used for a different request.", 409);
    }
    if (record.pending) {
      return {
        ...record.response,
        ok: false,
        status: 409,
        code: "REQUEST_IN_FLIGHT",
        error: "The same idempotency key is already being processed; no retry was sent.",
        replayed: true
      };
    }
    return { ...record.response, replayed: true };
  }

  async idempotent({ owner, operation, sessionId = "", key, parts, work }) {
    const cleanKey = normalizeIdempotencyKey(key);
    const print = fingerprint([owner, operation, sessionId, parts]);
    const mapKey = JSON.stringify([owner, operation, sessionId, cleanKey]);
    const pending = this.inflight.get(mapKey);
    if (pending) {
      if (pending.fingerprint !== print) {
        terminalProblem("IDEMPOTENCY_CONFLICT", "This idempotency key was already used for a different request.", 409);
      }
      return { ...await pending.promise, replayed: true };
    }

    const request = { owner, operation, sessionId, key: cleanKey };
    const existing = await this.store.getRequest(request);
    if (existing) return this.replay(existing, print);
    const reserved = await this.store.reserveRequest({ ...request, fingerprint: print });
    if (!reserved) {
      const record = await this.store.getRequest(request);
      return this.replay(record, print);
    }

    const promise = (async () => {
      let response;
      try {
        response = await work();
      } catch (error) {
        // Once a request is reserved, an uncertain outcome must not be
        // retried automatically. Validation errors also remain tied to this
        // key; callers can correct the request with a fresh key.
        response = {
          ok: false,
          status: error instanceof TerminalError ? error.status : 502,
          code: errorCode(error, "REQUEST_OUTCOME_UNCONFIRMED"),
          error: errorMessage(error, "The terminal request outcome is unconfirmed; do not retry automatically.")
        };
      }
      await this.store.putRequest({ ...request, fingerprint: print, response, pending: false });
      return response;
    })();
    this.inflight.set(mapKey, { fingerprint: print, promise });
    try {
      return await promise;
    } finally {
      if (this.inflight.get(mapKey)?.promise === promise) this.inflight.delete(mapKey);
    }
  }

  async createSession({ owner: rawOwner, body = {} } = {}) {
    const owner = normalizeOwner(rawOwner);
    const input = body || {};
    requireConfirmation(input, TERMINAL_CONFIRM.CREATE);
    const name = normalizeName(input.name);
    const { ttlMs, idleTimeoutMs } = validateSessionTimes(input);
    const { cols, rows } = validatePtySize(input.cols, input.rows);
    const key = normalizeIdempotencyKey(input.idempotencyKey);
    return this.idempotent({
      owner,
      operation: "create",
      key,
      parts: { name, ttlMs, idleTimeoutMs, cols, rows },
      work: () => this.createLocked({ owner, name, ttlMs, idleTimeoutMs, cols, rows, key })
    });
  }

  async createLocked({ owner, name, ttlMs, idleTimeoutMs, cols, rows, key }) {
    const previous = this.createLock;
    let release;
    this.createLock = new Promise((resolve) => { release = resolve; });
    await previous;
    try {
      const ownerActive = await this.store.activeCount(owner);
      const globalActive = await this.store.activeCount();
      if (ownerActive >= this.limits.maxActivePerOwner || globalActive >= this.limits.maxActiveGlobal) {
        terminalProblem("TERMINAL_SESSION_QUOTA", "Active terminal session quota reached. Destroy a session before creating another.", 429);
      }
      if (!this.rateLimiter.consume(`create:${owner}`, {
        now: this.now(), limit: this.limits.createRatePerMinute, windowMs: 60_000
      })) {
        terminalProblem("TERMINAL_RATE_LIMITED", "Terminal creation rate limit reached. Try again later.", 429);
      }

      const id = normalizeSessionId(this.idGenerator());
      const createdAt = this.iso();
      const session = {
        id,
        owner,
        name,
        status: "creating",
        retention: "session",
        provider: this.adapter.status?.().provider || null,
        sandboxId: null,
        pid: null,
        processId: null,
        cols,
        rows,
        ttlMs,
        idleTimeoutMs,
        createdAt,
        updatedAt: createdAt,
        lastActivityAt: createdAt,
        expiresAt: new Date(this.now() + ttlMs).toISOString(),
        idleExpiresAt: new Date(this.now() + idleTimeoutMs).toISOString(),
        outputBytes: 0,
        outputTruncated: false,
        cleanupStatus: "not_started",
        cleanupReason: null,
        errorCode: null
      };
      await this.store.createSession(session);
      let provider = null;
      try {
        provider = await this.adapter.create({
          session,
          idempotencyKey: key,
          onOutput: (text) => this.receiveOutput(id, text)
        });
        const validPid = provider?.pid === null || provider?.pid === undefined ||
          (Number.isInteger(provider.pid) && provider.pid > 0);
        const validProcessId = provider?.processId === null || provider?.processId === undefined ||
          (typeof provider.processId === "string" && /^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$/.test(provider.processId));
        const hasProcess = (Number.isInteger(provider?.pid) && provider.pid > 0) ||
          (typeof provider?.processId === "string" && provider.processId.length > 0);
        const expectedProvider = this.adapter.status?.().provider || null;
        if (!provider || typeof provider.sandboxId !== "string" || !provider.sandboxId ||
            !validPid || !validProcessId || !hasProcess ||
            (expectedProvider && provider.provider && provider.provider !== expectedProvider)) {
          terminalProblem("INVALID_PROVIDER_RECEIPT", "Terminal provider returned an invalid session receipt.", 502);
        }
        const active = await this.store.updateSession(id, {
          status: "active",
          provider: provider.provider || expectedProvider,
          sandboxId: provider.sandboxId,
          pid: provider.pid ?? null,
          processId: provider.processId ?? null,
          lastActivityAt: this.iso(),
          idleExpiresAt: new Date(this.now() + idleTimeoutMs).toISOString(),
          errorCode: null
        }, "creating");
        if (!active) terminalProblem("SESSION_STATE_CONFLICT", "Terminal session state changed during creation.", 409);
        return { ok: true, status: 200, session: publicTerminalSession(active) };
      } catch (error) {
        provider = provider || error?.providerReceipt || null;
        let cleanupStatus = error?.providerAttempted === false
          ? "not_started"
          : cleanupValue(error?.cleanupStatus || "unconfirmed");
        if (provider?.sandboxId && !CONFIRMED_CLEANUP.has(cleanupStatus)) {
          try {
            const receipt = await this.adapter.destroy({ session: { ...session, ...provider } });
            cleanupStatus = cleanupValue(receipt?.cleanupStatus ?? receipt?.cleanup);
          } catch {
            cleanupStatus = "unconfirmed";
          }
        }
        const failed = await this.store.updateSession(id, {
          status: "failed",
          provider: provider?.provider || session.provider,
          sandboxId: provider?.sandboxId || null,
          pid: provider?.pid ?? null,
          processId: provider?.processId ?? null,
          cleanupStatus,
          cleanupReason: "create_failed",
          errorCode: errorCode(error, "TERMINAL_CREATE_FAILED")
        }).catch(() => null);
        const cleanupConfirmed = CONFIRMED_CLEANUP.has(cleanupStatus) || cleanupStatus === "not_started";
        return {
          ok: false,
          status: error instanceof TerminalError ? error.status : 502,
          code: errorCode(error, "TERMINAL_CREATE_FAILED"),
          error: cleanupConfirmed
            ? errorMessage(error, "Terminal creation failed; no provider cleanup is pending.")
            : "Terminal creation failed and provider cleanup is unconfirmed. Check the provider dashboard before creating a replacement.",
          cleanupStatus,
          session: publicTerminalSession(failed || { ...session, status: "failed", cleanupStatus })
        };
      }
    } finally {
      release();
    }
  }

  receiveOutput(sessionId, value) {
    const previous = this.outputChains.get(sessionId) || Promise.resolve();
    const chain = previous.catch(() => {}).then(async () => {
      const before = await this.store.getSession(sessionId);
      if (!before || ["destroyed", "failed"].includes(before.status)) return;
      const result = await this.store.appendOutput(sessionId, String(value ?? ""), {
        maxBytes: this.limits.maxOutputBytesPerSession,
        maxChunkBytes: this.limits.maxOutputChunkBytes
      });
      if (result.truncated && !before.outputTruncated) {
        const limited = await this.store.updateSession(sessionId, {
          status: "output_limited",
          outputTruncated: true,
          errorCode: "OUTPUT_LIMIT"
        });
        if (limited) this.schedule(this.destroyBySystem(limited, "output_limit"));
      }
    }).catch(async () => {
      const current = await this.store.getSession(sessionId).catch(() => null);
      if (current && !["destroyed", "failed"].includes(current.status)) {
        await this.store.updateSession(sessionId, {
          status: "output_error",
          errorCode: "OUTPUT_STORE_ERROR"
        }).catch(() => null);
      }
    });
    this.outputChains.set(sessionId, chain);
    chain.then(
      () => { if (this.outputChains.get(sessionId) === chain) this.outputChains.delete(sessionId); },
      () => { if (this.outputChains.get(sessionId) === chain) this.outputChains.delete(sessionId); }
    );
    return chain;
  }

  assertUsable(session) {
    if (!INPUT_STATUSES.has(session.status)) {
      terminalProblem("SESSION_NOT_ACTIVE", "Terminal session is not accepting input.", 409);
    }
    const now = this.now();
    const expiresAt = Date.parse(session.expiresAt);
    const idleExpiresAt = Date.parse(session.idleExpiresAt);
    if (!Number.isFinite(expiresAt) || !Number.isFinite(idleExpiresAt)) {
      terminalProblem("SESSION_STATE_INVALID", "Terminal session expiry metadata is invalid; input was not sent.", 409);
    }
    if (expiresAt <= now || idleExpiresAt <= now) {
      this.schedule(this.destroyBySystem(session, "expired"));
      terminalProblem("SESSION_EXPIRED", "Terminal session expired; input was not sent.", 409);
    }
  }

  touchPatch(session) {
    return {
      status: "active",
      lastActivityAt: this.iso(),
      idleExpiresAt: new Date(this.now() + Number(session.idleTimeoutMs)).toISOString(),
      errorCode: null
    };
  }

  async sendInput({ owner: rawOwner, sessionId: rawSessionId, body = {} } = {}) {
    const owner = normalizeOwner(rawOwner);
    const sessionId = normalizeSessionId(rawSessionId);
    await this.ownedSession(owner, sessionId);
    const input = body || {};
    requireConfirmation(input, TERMINAL_CONFIRM.INPUT);
    if ((input.source || "user") !== "user") {
      terminalProblem("MODEL_TERMINAL_INPUT_DISABLED", "Model-proposed terminal input is disabled until a separate approval flow is implemented.", 403);
    }
    const data = validateTerminalInput(input.data);
    const key = normalizeIdempotencyKey(input.idempotencyKey);
    return this.idempotent({
      owner,
      operation: "input",
      sessionId,
      key,
      parts: { data, source: "user" },
      work: () => this.enqueueSession(sessionId, async () => {
        const session = await this.ownedSession(owner, sessionId);
        if (session.status !== "active" && INPUT_STATUSES.has(session.status)) {
          terminalProblem("RECONNECT_REQUIRED", "Reconnect explicitly and review output before sending more input.", 409);
        }
        this.assertUsable(session);
        if (typeof this.adapter.hasConnection === "function" && !this.adapter.hasConnection(sessionId)) {
          await this.markOutputGap(sessionId).catch(() => null);
          await this.store.updateSession(sessionId, {
            status: "reconnect_required",
            errorCode: "RECONNECT_REQUIRED"
          }).catch(() => null);
          terminalProblem("RECONNECT_REQUIRED", "The worker has no live PTY transport. Reconnect explicitly; input was not sent.", 409);
        }
        if (!this.rateLimiter.consume(`input:${owner}`, {
          now: this.now(), limit: this.limits.inputRatePerMinute, windowMs: 60_000
        })) {
          terminalProblem("TERMINAL_RATE_LIMITED", "Terminal input rate limit reached. Try again later.", 429);
        }
        try {
          await this.adapter.sendInput({
            session,
            data,
            onOutput: (text) => this.receiveOutput(sessionId, text)
          });
          const updated = await this.store.updateSession(sessionId, this.touchPatch(session));
          return {
            ok: true,
            status: 200,
            delivery: "queued",
            deliveryVerified: false,
            executionVerified: false,
            note: "Input was accepted for ordered runtime delivery; provider receipt, guest execution, and output are not independently verified.",
            session: publicTerminalSession(updated)
          };
        } catch (error) {
          await this.markOutputGap(sessionId).catch(() => null);
          const failed = await this.store.updateSession(sessionId, {
            status: "reconnect_required",
            errorCode: "INPUT_OUTCOME_UNCONFIRMED"
          }).catch(() => null);
          return {
            ok: false,
            status: 502,
            code: "INPUT_OUTCOME_UNCONFIRMED",
            error: "Terminal input may have reached the guest. Do not retry automatically; reconnect and review output first.",
            session: publicTerminalSession(failed || session)
          };
        }
      })
    });
  }

  async reconnectSession({ owner: rawOwner, sessionId: rawSessionId, body = {} } = {}) {
    const owner = normalizeOwner(rawOwner);
    const sessionId = normalizeSessionId(rawSessionId);
    await this.ownedSession(owner, sessionId);
    const input = body || {};
    requireConfirmation(input, TERMINAL_CONFIRM.RECONNECT);
    const key = normalizeIdempotencyKey(input.idempotencyKey);
    return this.idempotent({
      owner,
      operation: "reconnect",
      sessionId,
      key,
      parts: {},
      work: () => this.enqueueSession(sessionId, async () => {
        const session = await this.ownedSession(owner, sessionId);
        this.assertUsable(session);
        await this.markOutputGap(sessionId);
        await this.store.updateSession(sessionId, { status: "reconnecting", errorCode: null });
        try {
          const provider = await this.adapter.connect({
            session,
            force: true,
            onOutput: (text) => this.receiveOutput(sessionId, text)
          });
          if ((provider?.sandboxId && provider.sandboxId !== session.sandboxId) ||
              (provider?.pid && provider.pid !== session.pid) ||
              (provider?.processId && provider.processId !== session.processId) ||
              (provider?.provider && session.provider && provider.provider !== session.provider)) {
            terminalProblem("PROVIDER_SESSION_MISMATCH", "Reconnect returned a different provider session.", 502);
          }
          const updated = await this.store.updateSession(sessionId, this.touchPatch(session));
          return {
            ok: true,
            status: 200,
            transportConnected: true,
            liveExecutionVerified: false,
            outputGapWarning: "Output produced while no worker transport was connected may be missing; review outputGapCount/outputGapAfter.",
            session: publicTerminalSession(updated)
          };
        } catch (error) {
          const failed = await this.store.updateSession(sessionId, {
            status: "reconnect_required",
            errorCode: "RECONNECT_FAILED"
          }).catch(() => null);
          return {
            ok: false,
            status: error instanceof TerminalError ? error.status : 502,
            code: errorCode(error, "RECONNECT_FAILED"),
            error: errorMessage(error, "Terminal reconnect failed; the session is not confirmed live."),
            session: publicTerminalSession(failed || session)
          };
        }
      })
    });
  }

  async resizeSession({ owner: rawOwner, sessionId: rawSessionId, body = {} } = {}) {
    const owner = normalizeOwner(rawOwner);
    const sessionId = normalizeSessionId(rawSessionId);
    await this.ownedSession(owner, sessionId);
    const input = body || {};
    requireConfirmation(input, TERMINAL_CONFIRM.RESIZE);
    const { cols, rows } = validatePtySize(input.cols, input.rows);
    const key = normalizeIdempotencyKey(input.idempotencyKey);
    return this.idempotent({
      owner,
      operation: "resize",
      sessionId,
      key,
      parts: { cols, rows },
      work: () => this.enqueueSession(sessionId, async () => {
        const session = await this.ownedSession(owner, sessionId);
        if (session.status !== "active" && INPUT_STATUSES.has(session.status)) {
          terminalProblem("RECONNECT_REQUIRED", "Reconnect explicitly before resizing the terminal.", 409);
        }
        this.assertUsable(session);
        if (typeof this.adapter.hasConnection === "function" && !this.adapter.hasConnection(sessionId)) {
          await this.markOutputGap(sessionId).catch(() => null);
          await this.store.updateSession(sessionId, { status: "reconnect_required", errorCode: "RECONNECT_REQUIRED" }).catch(() => null);
          terminalProblem("RECONNECT_REQUIRED", "The worker has no live PTY transport. Resize was not sent.", 409);
        }
        try {
          await this.adapter.resize({
            session,
            cols,
            rows,
            onOutput: (text) => this.receiveOutput(sessionId, text)
          });
          const updated = await this.store.updateSession(sessionId, {
            ...this.touchPatch(session), cols, rows
          });
          return { ok: true, status: 200, session: publicTerminalSession(updated) };
        } catch (error) {
          return {
            ok: false,
            status: error instanceof TerminalError ? error.status : 502,
            code: errorCode(error, "RESIZE_FAILED"),
            error: errorMessage(error, "Terminal resize outcome is unconfirmed; review the session before retrying."),
            session: publicTerminalSession(session)
          };
        }
      })
    });
  }

  async pollOutput({ owner: rawOwner, sessionId: rawSessionId, after = 0, limit = TERMINAL_LIMITS.maxPollChunks } = {}) {
    const owner = normalizeOwner(rawOwner);
    const sessionId = normalizeSessionId(rawSessionId);
    const session = await this.ownedSession(owner, sessionId);
    const cursor = Number(after);
    const count = Number(limit);
    if (!Number.isSafeInteger(cursor) || cursor < 0 || !Number.isInteger(count) || count < 1 || count > this.limits.maxPollChunks) {
      terminalProblem("INVALID_OUTPUT_CURSOR", "Output cursor or poll limit is invalid.");
    }
    const output = await this.store.listOutput(sessionId, {
      after: cursor,
      limit: count,
      maxBytes: this.limits.maxPollBytes
    });
    return { ok: true, status: 200, session: publicTerminalSession(session), output };
  }

  async listSessions({ owner: rawOwner } = {}) {
    const owner = normalizeOwner(rawOwner);
    const sessions = await this.store.listSessions({ owner, limit: this.limits.maxSessionsListed });
    return { ok: true, status: 200, sessions: sessions.map(publicTerminalSession) };
  }

  async getSession({ owner: rawOwner, sessionId: rawSessionId } = {}) {
    const owner = normalizeOwner(rawOwner);
    const sessionId = normalizeSessionId(rawSessionId);
    const session = await this.ownedSession(owner, sessionId);
    return { ok: true, status: 200, session: publicTerminalSession(session) };
  }

  async destroySession({ owner: rawOwner, sessionId: rawSessionId, body = {} } = {}) {
    const owner = normalizeOwner(rawOwner);
    const sessionId = normalizeSessionId(rawSessionId);
    await this.ownedSession(owner, sessionId);
    const input = body || {};
    requireConfirmation(input, TERMINAL_CONFIRM.DESTROY);
    const key = normalizeIdempotencyKey(input.idempotencyKey);
    return this.idempotent({
      owner,
      operation: "destroy",
      sessionId,
      key,
      parts: { reason: "user" },
      work: () => this.enqueueSession(sessionId, () => this.destroyOwned(owner, sessionId, "user"))
    });
  }

  async destroyBySystem(session, reason) {
    const cleanReason = String(reason).toLowerCase().slice(0, 32) || "safety";
    const keyReason = cleanReason.replace(/[^a-z0-9-]/g, "-");
    const key = `safety-${session.id}-${keyReason}`.slice(0, 255);
    return this.idempotent({
      owner: session.owner,
      operation: "safety_destroy",
      sessionId: session.id,
      key,
      parts: { reason: cleanReason },
      work: () => this.enqueueSession(session.id, () => this.destroyOwned(session.owner, session.id, cleanReason))
    });
  }

  async destroyOwned(owner, sessionId, reason) {
    const session = await this.ownedSession(owner, sessionId);
    if (CONFIRMED_CLEANUP.has(session.cleanupStatus)) {
      const confirmed = session.status === "destroyed"
        ? session
        : await this.store.updateSession(sessionId, { status: "destroyed", errorCode: null });
      return {
        ok: true,
        status: 200,
        cleanupStatus: session.cleanupStatus,
        session: publicTerminalSession(confirmed)
      };
    }
    await this.store.updateSession(sessionId, {
      status: "destroying",
      cleanupStatus: "running",
      cleanupReason: reason,
      errorCode: null
    });
    let cleanupStatus = "unconfirmed";
    try {
      const receipt = await this.adapter.destroy({ session });
      cleanupStatus = cleanupValue(receipt?.cleanupStatus ?? receipt?.cleanup);
    } catch {
      cleanupStatus = "unconfirmed";
    }
    const confirmed = CONFIRMED_CLEANUP.has(cleanupStatus);
    const updated = await this.store.updateSession(sessionId, {
      status: confirmed ? "destroyed" : "cleanup_unconfirmed",
      cleanupStatus,
      cleanupReason: reason,
      errorCode: confirmed ? null : "CLEANUP_UNCONFIRMED"
    });
    return {
      ok: confirmed,
      status: confirmed ? 200 : 502,
      code: confirmed ? null : "CLEANUP_UNCONFIRMED",
      error: confirmed ? null : "Terminal cleanup could not be confirmed. Check the provider dashboard before retrying.",
      cleanupStatus,
      session: publicTerminalSession(updated)
    };
  }

  async cleanupDuringRecovery(session, reason) {
    let target = session;
    if (!target.sandboxId && typeof this.adapter.findSessionResources === "function") {
      try {
        const match = await this.adapter.findSessionResources(session);
        if (match?.status === "unique" && typeof match.sandboxIds?.[0] === "string") {
          target = { ...session, sandboxId: match.sandboxIds[0] };
        }
      } catch {
        // Reconciliation failure is explicitly unconfirmed, never absence.
      }
    }
    let cleanupStatus = "unconfirmed";
    if (target.sandboxId) {
      try {
        const receipt = await this.adapter.destroy({ session: target });
        cleanupStatus = cleanupValue(receipt?.cleanupStatus ?? receipt?.cleanup);
      } catch {
        cleanupStatus = "unconfirmed";
      }
    }
    const confirmed = CONFIRMED_CLEANUP.has(cleanupStatus);
    const updated = await this.store.updateSession(session.id, {
      status: confirmed ? "destroyed" : "cleanup_unconfirmed",
      sandboxId: target.sandboxId || session.sandboxId || null,
      cleanupStatus,
      cleanupReason: reason,
      errorCode: confirmed ? null : "CLEANUP_UNCONFIRMED"
    });
    return { confirmed, session: publicTerminalSession(updated) };
  }

  async recoverFromRestart() {
    // This method must run before the worker accepts traffic and only with a
    // single active replica. Another live worker could still own these requests.
    const pendingRequestsRecovered = await this.store.recoverPendingRequests();
    const sessions = await this.store.listAllSessions();
    const receipt = {
      ok: true,
      pendingRequestsRecovered,
      reconnectRequired: 0,
      cleanupConfirmed: 0,
      cleanupUnconfirmed: 0
    };
    for (const session of sessions) {
      if (CONFIRMED_CLEANUP.has(session.cleanupStatus)) continue;
      if (session.status === "failed" && session.cleanupStatus === "not_started") continue;
      const expiresAt = Date.parse(session.expiresAt);
      const idleExpiresAt = Date.parse(session.idleExpiresAt);
      const expired = !Number.isFinite(expiresAt) || !Number.isFinite(idleExpiresAt) ||
        expiresAt <= this.now() || idleExpiresAt <= this.now();
      const needsCleanup = expired || ["creating", "destroying", "cleanup_unconfirmed", "failed"].includes(session.status) ||
        ["unconfirmed", "running"].includes(session.cleanupStatus);
      if (needsCleanup) {
        const cleaned = await this.cleanupDuringRecovery(session, expired ? "expired" : "worker_recovery");
        if (cleaned.confirmed) receipt.cleanupConfirmed += 1;
        else receipt.cleanupUnconfirmed += 1;
        continue;
      }
      if (["active", "reconnecting", "reconnect_required", "output_limited", "output_error"].includes(session.status)) {
        await this.markOutputGap(session.id);
        await this.store.updateSession(session.id, {
          status: "reconnect_required",
          errorCode: "WORKER_RESTART_RECONNECT_REQUIRED"
        });
        receipt.reconnectRequired += 1;
      }
    }
    return receipt;
  }

  async prepareForDisconnect() {
    const sessions = await this.store.listAllSessions();
    let marked = 0;
    for (const session of sessions) {
      if (!["active", "reconnecting", "output_limited", "output_error"].includes(session.status)) continue;
      if (CONFIRMED_CLEANUP.has(session.cleanupStatus)) continue;
      await this.markOutputGap(session.id);
      await this.store.updateSession(session.id, {
        status: "reconnect_required",
        errorCode: "WORKER_DISCONNECTED"
      });
      marked += 1;
    }
    return { ok: true, reconnectRequired: marked };
  }

  async sweepExpired() {
    const sessions = await this.store.listActiveSessions();
    const receipts = [];
    for (const session of sessions) {
      const now = this.now();
      const expiresAt = Date.parse(session.expiresAt);
      const idleExpiresAt = Date.parse(session.idleExpiresAt);
      if (!Number.isFinite(expiresAt) || !Number.isFinite(idleExpiresAt)) {
        receipts.push(await this.destroyBySystem(session, "invalid_expiry"));
      } else if (expiresAt <= now || idleExpiresAt <= now) {
        receipts.push(await this.destroyBySystem(session, "expired"));
      }
    }
    return receipts;
  }

  startSweeper(intervalMs = 30_000) {
    if (this.sweeper) return this.sweeper;
    this.sweeper = setInterval(() => {
      this.sweepExpired().catch(() => {});
    }, Math.max(1_000, Number(intervalMs) || 30_000));
    this.sweeper.unref?.();
    return this.sweeper;
  }

  stopSweeper() {
    if (this.sweeper) clearInterval(this.sweeper);
    this.sweeper = null;
  }

  async close() {
    this.stopSweeper();
    await this.flush();
  }
}
