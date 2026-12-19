import crypto from "node:crypto";

export const TERMINAL_CONFIRM = Object.freeze({
  CREATE: "CREATE_TERMINAL_SESSION",
  INPUT: "SEND_TERMINAL_INPUT",
  RECONNECT: "RECONNECT_TERMINAL_SESSION",
  RESIZE: "RESIZE_TERMINAL_SESSION",
  DESTROY: "DESTROY_TERMINAL_SESSION"
});

export const TERMINAL_LIMITS = Object.freeze({
  defaultSessionTtlMs: 30 * 60_000,
  minSessionTtlMs: 60_000,
  // Conservative initial safety bound, independent of any provider plan.
  // Raising it requires a fresh resource/cleanup review.
  maxSessionTtlMs: 50 * 60_000,
  defaultIdleTimeoutMs: 10 * 60_000,
  minIdleTimeoutMs: 60_000,
  maxIdleTimeoutMs: 30 * 60_000,
  maxInputChars: 4_000,
  maxInputBytes: 8_000,
  maxOutputBytesPerSession: 64_000,
  maxOutputChunkBytes: 4_000,
  maxPollBytes: 12_000,
  maxPollChunks: 100,
  maxActivePerOwner: 2,
  maxActiveGlobal: 20,
  createRatePerMinute: 5,
  inputRatePerMinute: 30,
  maxSessionsListed: 20,
  maxNameChars: 80
});

export class TerminalError extends Error {
  constructor(code, message, status = 400, details = undefined) {
    super(message);
    this.name = "TerminalError";
    this.code = code;
    this.status = status;
    this.details = details;
  }
}

export function terminalProblem(code, message, status = 400, details = undefined) {
  throw new TerminalError(code, message, status, details);
}

export function normalizeOwner(value) {
  const owner = String(value || "").trim();
  if (!/^(?:device|user):[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$/.test(owner)) {
    terminalProblem("INVALID_OWNER", "A device- or user-scoped owner is required.", 401);
  }
  return owner;
}

export function normalizeSessionId(value) {
  const id = String(value || "").trim();
  if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$/.test(id)) {
    terminalProblem("INVALID_SESSION", "A valid server-issued terminal session ID is required.");
  }
  return id;
}

export function normalizeName(value) {
  const name = String(value || "Terminal").trim();
  if (!name || name.length > TERMINAL_LIMITS.maxNameChars || /[\u0000-\u001f\u007f]/.test(name)) {
    terminalProblem("INVALID_SESSION_NAME", `Session name must be 1–${TERMINAL_LIMITS.maxNameChars} printable characters.`);
  }
  return name;
}

export function normalizeIdempotencyKey(value) {
  const key = String(value || "").trim();
  // Stable caller-owned key for provider-agnostic request deduplication.
  if (!/^[a-z0-9](?:[a-z0-9-]{0,253}[a-z0-9])?$/.test(key)) {
    terminalProblem("INVALID_IDEMPOTENCY_KEY", "Use a lowercase idempotency key of 1–255 letters, digits, or hyphens.");
  }
  return key;
}

export function requireConfirmation(body, expected) {
  if (body?.confirm !== expected) {
    terminalProblem("CONFIRMATION_REQUIRED", "Explicit terminal confirmation is required.", 400);
  }
}

export function validateTerminalInput(value) {
  if (typeof value !== "string" || value.length === 0) {
    terminalProblem("INVALID_TERMINAL_INPUT", "Terminal input must be a non-empty string.");
  }
  if (value.length > TERMINAL_LIMITS.maxInputChars || Buffer.byteLength(value, "utf8") > TERMINAL_LIMITS.maxInputBytes) {
    terminalProblem("TERMINAL_INPUT_TOO_LARGE", "Keep each terminal input within the configured character and byte limits.", 413);
  }
  if (value.includes("\u0000")) terminalProblem("INVALID_TERMINAL_INPUT", "NUL characters are not allowed in terminal input.");
  return value;
}

export function validatePtySize(cols = 80, rows = 24) {
  const cleanCols = Number(cols);
  const cleanRows = Number(rows);
  if (!Number.isInteger(cleanCols) || cleanCols < 20 || cleanCols > 300 ||
      !Number.isInteger(cleanRows) || cleanRows < 5 || cleanRows > 100) {
    terminalProblem("INVALID_PTY_SIZE", "PTY columns must be 20–300 and rows must be 5–100.");
  }
  return { cols: cleanCols, rows: cleanRows };
}

export function validateSessionTimes(body = {}) {
  const ttlMs = body.ttlMs === undefined ? TERMINAL_LIMITS.defaultSessionTtlMs : Number(body.ttlMs);
  const idleTimeoutMs = body.idleTimeoutMs === undefined
    ? Math.min(TERMINAL_LIMITS.defaultIdleTimeoutMs, ttlMs)
    : Number(body.idleTimeoutMs);
  if (!Number.isInteger(ttlMs) || ttlMs < TERMINAL_LIMITS.minSessionTtlMs || ttlMs > TERMINAL_LIMITS.maxSessionTtlMs) {
    terminalProblem("INVALID_SESSION_TTL", `ttlMs must be between ${TERMINAL_LIMITS.minSessionTtlMs} and ${TERMINAL_LIMITS.maxSessionTtlMs}.`);
  }
  if (!Number.isInteger(idleTimeoutMs) || idleTimeoutMs < TERMINAL_LIMITS.minIdleTimeoutMs ||
      idleTimeoutMs > TERMINAL_LIMITS.maxIdleTimeoutMs || idleTimeoutMs > ttlMs) {
    terminalProblem("INVALID_IDLE_TIMEOUT", "idleTimeoutMs is outside the allowed range or exceeds ttlMs.");
  }
  return { ttlMs, idleTimeoutMs };
}

export function fingerprint(parts) {
  return crypto.createHash("sha256").update(JSON.stringify(parts)).digest("hex");
}

/** Only non-provider metadata is returned to APK/Brain callers. */
export function publicTerminalSession(session) {
  if (!session) return null;
  return {
    id: session.id,
    name: session.name,
    status: session.status,
    retention: session.retention,
    provider: session.provider || null,
    createdAt: session.createdAt,
    updatedAt: session.updatedAt,
    lastActivityAt: session.lastActivityAt,
    expiresAt: session.expiresAt,
    idleExpiresAt: session.idleExpiresAt,
    cols: session.cols,
    rows: session.rows,
    outputBytes: session.outputBytes || 0,
    outputTruncated: session.outputTruncated === true,
    outputGapCount: Number(session.outputGapCount || 0),
    outputGapAfter: Number.isInteger(session.outputGapAfter) ? session.outputGapAfter : null,
    cleanupStatus: session.cleanupStatus || "not_started",
    cleanupReason: session.cleanupReason || null,
    errorCode: session.errorCode || null
  };
}

export function safeTerminalError(error) {
  if (error instanceof TerminalError) {
    return { ok: false, code: error.code, error: error.message, status: error.status, details: error.details };
  }
  return {
    ok: false,
    code: "TERMINAL_PROVIDER_ERROR",
    error: "The terminal provider could not complete the request. No execution or cleanup is assumed.",
    status: 502
  };
}

/** Per-process backstop only; the worker/store must enforce distributed quotas. */
export class SlidingWindowRateLimiter {
  constructor() {
    this.hits = new Map();
  }

  consume(key, { now, limit, windowMs = 60_000 }) {
    const recent = (this.hits.get(key) || []).filter((at) => now - at < windowMs);
    if (recent.length >= limit) {
      this.hits.set(key, recent);
      return false;
    }
    recent.push(now);
    this.hits.set(key, recent);
    if (this.hits.size > 1_000) {
      for (const [candidate, values] of this.hits) {
        if (!values.some((at) => now - at < windowMs)) this.hits.delete(candidate);
      }
    }
    return true;
  }
}
