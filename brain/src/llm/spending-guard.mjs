/**
 * Local, fail-closed spending controls for every LLM network adapter.
 *
 * This is deliberately not a billing integration. It cannot see an Arena or
 * provider balance, and a serverless deployment with several isolated
 * filesystems cannot provide a global cap. The safe default is therefore no
 * remote model request at all. A remote request needs explicit opt-in and
 * positive request, token, and USD budgets. Loopback inference is treated as
 * local compute, never as evidence of a free remote provider.
 */
import crypto from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { ModelUnavailable, priceFor } from "./models.mjs";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
export const DEFAULT_SPENDING_LEDGER_PATH = path.resolve(__dirname, "../../data/spending-ledger.json");

/**
 * Serverless hosts (Vercel, AWS Lambda) mount the code read-only, so the
 * repo-relative ledger cannot be written and every paid call would fail.
 * There the default moves to the writable temp dir. Limits then hold per
 * warm instance only; set JARVIS_SPENDING_LEDGER_PATH to override.
 */
export function defaultLedgerPath(env = process.env) {
  if (env?.JARVIS_SPENDING_LEDGER_PATH) return path.resolve(env.JARVIS_SPENDING_LEDGER_PATH);
  if (env?.VERCEL || env?.AWS_LAMBDA_FUNCTION_NAME) return path.join(os.tmpdir(), "marcus-spending-ledger.json");
  return DEFAULT_SPENDING_LEDGER_PATH;
}
const DAY_MS = 24 * 60 * 60 * 1000;
const MONTH_MS = 30 * DAY_MS;
const MAX_LEDGER_RECORDS = 2000;

// Absolute ceilings limit accidental configuration mistakes as well as requests.
export const SPENDING_ABSOLUTE_LIMITS = Object.freeze({
  inputTokensPerRequest: 32_768,
  outputTokensPerRequest: 4_096,
  requestsPerDay: 100,
  requestsPerMonth: 1_000,
  tokensPerDay: 250_000,
  tokensPerMonth: 2_000_000,
  usdPerRequest: 5,
  usdPerDay: 25,
  usdPerMonth: 100
});

export class SpendingLimitError extends ModelUnavailable {
  constructor(code, message, { resetAt = null } = {}) {
    super(message, { resetAt });
    this.name = "SpendingLimitError";
    this.code = code;
    this.status = 503;
  }
}

function booleanValue(value, fallback = false) {
  if (value === undefined || value === null || value === "") return fallback;
  const normalized = String(value).trim().toLowerCase();
  if (["true", "1", "yes", "on"].includes(normalized)) return true;
  if (["false", "0", "no", "off"].includes(normalized)) return false;
  throw new SpendingLimitError(
    "SPENDING_CONFIG_INVALID",
    `Expected a boolean spending flag, received ${JSON.stringify(String(value)).slice(0, 80)}. Remote requests remain blocked.`
  );
}

function numberValue(env, key, fallback, { integer = false, minimum = 0 } = {}) {
  const raw = env[key];
  if (raw === undefined || raw === null || raw === "") return fallback;
  const value = Number(raw);
  if (!Number.isFinite(value) || (integer && !Number.isInteger(value)) || value < minimum) {
    throw new SpendingLimitError(
      "SPENDING_CONFIG_INVALID",
      `${key} must be ${integer ? "an integer" : "a number"} >= ${minimum}. Remote requests remain blocked.`
    );
  }
  return value;
}

function boundedNumber(value, absolute, key, { integer = false } = {}) {
  if (value > absolute) {
    throw new SpendingLimitError(
      "SPENDING_CONFIG_INVALID",
      `${key} exceeds the absolute safety ceiling of ${absolute}. Remote requests remain blocked.`
    );
  }
  return integer ? Math.floor(value) : value;
}

/** Read policy on every call so an operator can stop new work without a restart. */
export function spendingPolicy(env = process.env) {
  // Free tiers are limited by the provider, so the owner can switch the local
  // day/month ceilings off and let the provider's own quota be the only limit.
  // Per-request ceilings stay on: they protect a single runaway request.
  const hardCaps = String(env.JARVIS_REMOTE_HARD_CAPS ?? "true").trim().toLowerCase() !== "false";
  const windowCap = (absolute, key) => (hardCaps
    ? boundedNumber(numberValue(env, key, 0, { integer: true }), absolute, key, { integer: true })
    : Infinity);
  const policy = {
    capsEnabled: hardCaps,
    remoteEnabled: booleanValue(env.JARVIS_REMOTE_LLM_ENABLED, false),
    emergencyStop: booleanValue(env.JARVIS_SPENDING_EMERGENCY_STOP, false),
    visionEnabled: booleanValue(env.JARVIS_REMOTE_VISION_ENABLED, false),
    frontierEnabled: booleanValue(env.JARVIS_REMOTE_FRONTIER_ENABLED, false),
    maxInputTokens: boundedNumber(
      numberValue(env, "JARVIS_REMOTE_MAX_INPUT_TOKENS", 32_768, { integer: true }),
      SPENDING_ABSOLUTE_LIMITS.inputTokensPerRequest,
      "JARVIS_REMOTE_MAX_INPUT_TOKENS",
      { integer: true }
    ),
    maxOutputTokens: boundedNumber(
      numberValue(env, "JARVIS_REMOTE_MAX_OUTPUT_TOKENS", 4_096, { integer: true, minimum: 1 }),
      SPENDING_ABSOLUTE_LIMITS.outputTokensPerRequest,
      "JARVIS_REMOTE_MAX_OUTPUT_TOKENS",
      { integer: true }
    ),
    requestsPerDay: windowCap(SPENDING_ABSOLUTE_LIMITS.requestsPerDay, "JARVIS_REMOTE_REQUEST_LIMIT_DAY"),
    requestsPerMonth: windowCap(SPENDING_ABSOLUTE_LIMITS.requestsPerMonth, "JARVIS_REMOTE_REQUEST_LIMIT_MONTH"),
    tokensPerDay: windowCap(SPENDING_ABSOLUTE_LIMITS.tokensPerDay, "JARVIS_REMOTE_TOKEN_LIMIT_DAY"),
    tokensPerMonth: windowCap(SPENDING_ABSOLUTE_LIMITS.tokensPerMonth, "JARVIS_REMOTE_TOKEN_LIMIT_MONTH"),
    usdPerRequest: boundedNumber(
      numberValue(env, "JARVIS_REMOTE_USD_LIMIT_REQUEST", 0),
      SPENDING_ABSOLUTE_LIMITS.usdPerRequest,
      "JARVIS_REMOTE_USD_LIMIT_REQUEST"
    ),
    usdPerDay: hardCaps
      ? boundedNumber(
        numberValue(env, "JARVIS_REMOTE_USD_LIMIT_DAY", 0),
        SPENDING_ABSOLUTE_LIMITS.usdPerDay,
        "JARVIS_REMOTE_USD_LIMIT_DAY"
      )
      : Infinity,
    usdPerMonth: hardCaps
      ? boundedNumber(
        numberValue(env, "JARVIS_REMOTE_USD_LIMIT_MONTH", 0),
        SPENDING_ABSOLUTE_LIMITS.usdPerMonth,
        "JARVIS_REMOTE_USD_LIMIT_MONTH"
      )
      : Infinity
  };
  return policy;
}

export function isLoopbackModelUrl(value) {
  try {
    const url = new URL(String(value || ""));
    return ["http:", "https:"].includes(url.protocol) &&
      ["localhost", "127.0.0.1", "::1", "[::1]"].includes(url.hostname.toLowerCase());
  } catch {
    return false;
  }
}

export function taskTier(task = "general", hasImage = false) {
  const value = String(task || "general").toLowerCase();
  if (hasImage || ["vision", "screen_understanding", "screen"].includes(value)) return "vision";
  if (["plan_hard", "research", "complex_planning", "reasoning"].includes(value)) {
    return "frontier";
  }
  // Compound phone workflows and multi-step Flash plans run on the normal
  // smart route: a single configured model can serve chat, action planning and
  // compound workflows without requiring a separate frontier key.
  if (["multi_step_automation", "workflow_planning"].includes(value)) {
    return "smart";
  }
  if (["route", "classify", "classification", "extract", "extraction", "quick_command", "speed"].includes(value)) {
    return "fast";
  }
  if (value === "embedding" || value === "embeddings") return "embedding";
  return "smart";
}

const TIER_OUTPUT_DEFAULTS = { fast: 256, smart: 512, frontier: 1024, vision: 512, embedding: 0 };
const TIER_OUTPUT_CAPS = { fast: 512, smart: 1024, frontier: 2048, vision: 512, embedding: 0 };

function textTokens(value) {
  const text = String(value ?? "");
  // Do not truncate the estimate: an oversized prompt must be rejected, not
  // made to look cheap by slicing it before accounting.
  return Math.ceil(text.length / 4);
}

function contentTokens(content, depth = 0) {
  if (typeof content === "string") return textTokens(content);
  if (content === null || content === undefined) return 0;
  if (typeof content !== "object") return textTokens(content);
  // Do not let depth or cycles make a large payload look small. Normal
  // provider messages are shallow; pathological structures fail the input cap.
  if (depth > 8) return SPENDING_ABSOLUTE_LIMITS.inputTokensPerRequest + 1;
  if (Array.isArray(content)) return content.reduce((sum, item) => sum + contentTokens(item, depth + 1), 0);
  if (["image", "image_url", "input_image"].includes(content.type) || content.image_url || content.inlineData) {
    return 1024;
  }
  if (typeof content.text === "string") return textTokens(content.text);
  try {
    return textTokens(JSON.stringify(content) ?? String(content));
  } catch {
    return SPENDING_ABSOLUTE_LIMITS.inputTokensPerRequest + 1;
  }
}

export function estimateInputTokens(messages) {
  if (!Array.isArray(messages)) return SPENDING_ABSOLUTE_LIMITS.inputTokensPerRequest + 1;
  return messages.reduce((sum, message) => {
    if (!message || typeof message !== "object") return sum + textTokens(message);
    const hasGeminiParts = Array.isArray(message.geminiContent?.parts);
    const hasContent = message.content !== undefined && message.content !== null;
    const hasParts = message.parts !== undefined && message.parts !== null;
    const content = hasGeminiParts
      ? contentTokens(message.geminiContent.parts)
      : hasContent || hasParts
        ? contentTokens(message.content) + contentTokens(message.parts)
        : contentTokens(message);
    return sum + textTokens(message.role) + content;
  }, 0);
}

export function containsImageContent(messages) {
  if (!Array.isArray(messages)) return false;
  const visit = (value, depth = 0) => {
    if (!value || typeof value !== "object") return false;
    // Treat pathological depth as requiring vision/input review rather than
    // accidentally hiding an image below the traversal limit.
    if (depth > 8) return true;
    if (["image", "image_url", "input_image"].includes(value.type) || value.image_url || value.inlineData) return true;
    return Object.values(value).some((child) => visit(child, depth + 1));
  };
  return visit(messages);
}

export function normalizeUsage(usage = {}) {
  const value = usage && typeof usage === "object" ? usage : {};
  const number = (...keys) => {
    for (const key of keys) {
      const candidate = Number(value[key]);
      if (Number.isFinite(candidate) && candidate >= 0) return candidate;
    }
    return null;
  };
  const input = number("input", "input_tokens", "prompt_tokens", "promptTokenCount", "prompt_token_count");
  const reportedOutput = number("output", "output_tokens", "completion_tokens", "candidatesTokenCount", "candidates_token_count");
  const reportedThoughts = number("thoughtsTokenCount", "thoughts_token_count");
  const thoughts = reportedThoughts || 0;
  // Gemini reports candidate and thinking tokens separately. Normalized
  // geminiUsage output already includes thoughts and omits the raw field, so
  // this adds them exactly once for both raw and normalized provider usage.
  const output = reportedOutput === null && reportedThoughts === null
    ? null
    : (reportedOutput || 0) + thoughts;
  const total = number("total_tokens", "totalTokens", "totalTokenCount");
  const cacheRead = number("cacheRead", "cache_read_tokens", "cached_tokens", "cachedContentTokenCount") || 0;
  return {
    input,
    output,
    total,
    cacheRead,
    thoughts,
    reported: input !== null || output !== null || total !== null
  };
}

function hasPrice(model) {
  const price = priceFor(model);
  return Number(price.input) > 0 || Number(price.output) > 0 || Number(price.cacheRead) > 0;
}

/** Unknown prices use a conservative estimate; they are never treated as free. */
export function estimatedCostUsd(model, usage = {}) {
  const price = hasPrice(model)
    ? priceFor(model)
    : { input: 20, output: 80, cacheRead: 20 };
  const input = Number(usage.input || 0);
  const output = Number(usage.output || 0);
  const cacheRead = Number(usage.cacheRead || 0);
  return (input * price.input + output * price.output + cacheRead * price.cacheRead) / 1_000_000;
}

function freshLedger() {
  return { version: 1, emergencyStop: { stopped: false, reason: "", at: null }, requests: [] };
}

function normalizeLedger(value) {
  const invalid = () => new SpendingLimitError(
    "SPENDING_LEDGER_INVALID",
    "Spending ledger is invalid; remote requests remain blocked."
  );
  if (!value || typeof value !== "object" || Array.isArray(value) || !Array.isArray(value.requests)) {
    throw invalid();
  }
  let emergencyStop = { stopped: false, reason: "", at: null };
  if (value.emergencyStop !== undefined) {
    const stop = value.emergencyStop;
    if (!stop || typeof stop !== "object" || Array.isArray(stop) || typeof stop.stopped !== "boolean") {
      throw invalid();
    }
    emergencyStop = {
      stopped: stop.stopped,
      reason: String(stop.reason || "").slice(0, 300),
      at: stop.at || null
    };
  }
  const numericFields = [
    "reservedInputTokens", "reservedOutputTokens", "reservedTokens", "accountingTokens",
    "estimatedUsd", "accountingUsd", "inputTokens", "outputTokens", "totalTokens"
  ];
  const requests = value.requests.map((row) => {
    if (!row || typeof row !== "object" || Array.isArray(row) ||
        typeof row.id !== "string" || !row.id || !Number.isFinite(new Date(row.createdAt).getTime())) {
      throw invalid();
    }
    if (row.local !== undefined && typeof row.local !== "boolean") throw invalid();
    if (row.status !== undefined && !["reserved", "completed", "failed"].includes(row.status)) throw invalid();
    for (const field of numericFields) {
      if (row[field] !== undefined && (typeof row[field] !== "number" || !Number.isFinite(row[field]) || row[field] < 0)) {
        throw invalid();
      }
    }
    return row;
  });
  return { version: 1, emergencyStop, requests };
}

function pruneLedger(rows, nowMs) {
  // Never silently evict an active reservation or a record still inside the
  // monthly accounting window. If the local file is full, deny new work rather
  // than resetting the effective budget by dropping history.
  const retained = rows.filter((row) =>
    row.status === "reserved" || new Date(row.createdAt).getTime() >= nowMs - MONTH_MS
  );
  if (retained.length > MAX_LEDGER_RECORDS) {
    throw new SpendingLimitError(
      "SPENDING_LEDGER_FULL",
      "Spending ledger retention limit reached; remote requests remain blocked until an operator reconciles it."
    );
  }
  return retained;
}

async function acquireFileLock(filePath) {
  const lockPath = `${filePath}.lock`;
  const started = Date.now();
  while (true) {
    try {
      const handle = await fs.promises.open(lockPath, "wx", 0o600);
      await handle.writeFile(`${process.pid}:${Date.now()}`);
      await handle.close();
      return lockPath;
    } catch (error) {
      if (error?.code !== "EEXIST") throw error;
      try {
        const stat = await fs.promises.stat(lockPath);
        if (Date.now() - stat.mtimeMs > 30_000) await fs.promises.unlink(lockPath);
      } catch (statError) {
        if (statError?.code !== "ENOENT") throw statError;
      }
      if (Date.now() - started > 5_000) {
        throw new SpendingLimitError("SPENDING_LEDGER_BUSY", "Could not acquire the local spending ledger lock; request blocked.");
      }
      await new Promise((resolve) => setTimeout(resolve, 20));
    }
  }
}

export class JsonSpendingLedger {
  constructor(filePath = DEFAULT_SPENDING_LEDGER_PATH) {
    this.filePath = path.resolve(filePath);
    this.queue = Promise.resolve();
  }

  _read() {
    try {
      return normalizeLedger(JSON.parse(fs.readFileSync(this.filePath, "utf8")));
    } catch (error) {
      if (error?.code === "ENOENT") return freshLedger();
      if (error instanceof SpendingLimitError) throw error;
      throw new SpendingLimitError("SPENDING_LEDGER_INVALID", "Spending ledger could not be read; remote requests remain blocked.");
    }
  }

  _write(state) {
    fs.mkdirSync(path.dirname(this.filePath), { recursive: true, mode: 0o700 });
    const temporary = `${this.filePath}.${process.pid}.${crypto.randomBytes(4).toString("hex")}.tmp`;
    fs.writeFileSync(temporary, JSON.stringify(state), { mode: 0o600 });
    fs.renameSync(temporary, this.filePath);
  }

  transaction(mutator) {
    const run = this.queue.then(async () => {
      await fs.promises.mkdir(path.dirname(this.filePath), { recursive: true, mode: 0o700 });
      const lockPath = await acquireFileLock(this.filePath);
      try {
        const state = this._read();
        const result = await mutator(state);
        this._write(state);
        return result;
      } finally {
        await fs.promises.unlink(lockPath).catch(() => {});
      }
    });
    this.queue = run.catch(() => {});
    return run;
  }

  async snapshot() {
    await this.queue;
    return this._read();
  }
}

export class MemorySpendingLedger {
  constructor() {
    this.state = freshLedger();
    this.queue = Promise.resolve();
  }

  transaction(mutator) {
    const run = this.queue.then(async () => mutator(this.state));
    this.queue = run.catch(() => {});
    return run;
  }

  async snapshot() {
    await this.queue;
    return this.state;
  }
}

function recentRequests(state, nowMs, windowMs) {
  const since = nowMs - windowMs;
  return state.requests.filter((row) => {
    const at = new Date(row.createdAt).getTime();
    return Number.isFinite(at) && at >= since && at <= nowMs + 1000;
  });
}

function conservativeRowNumber(row, fields) {
  const values = fields.filter((field) => row[field] !== undefined).map((field) => {
    const value = Number(row[field]);
    if (!Number.isFinite(value) || value < 0) {
      throw new SpendingLimitError("SPENDING_LEDGER_INVALID", "Spending ledger contains invalid accounting; remote requests remain blocked.");
    }
    return value;
  });
  if (!values.length) {
    throw new SpendingLimitError("SPENDING_LEDGER_INVALID", "Spending ledger row has no accounting value; remote requests remain blocked.");
  }
  // A corrupted/legacy row must not lower the effective usage by choosing a
  // smaller duplicate field.
  return Math.max(...values);
}

function sumTokens(rows) {
  return rows.reduce((sum, row) => sum + conservativeRowNumber(row, ["accountingTokens", "reservedTokens"]), 0);
}

function sumCost(rows) {
  return rows.reduce((sum, row) => sum + conservativeRowNumber(row, ["accountingUsd", "estimatedUsd"]), 0);
}

function assertRemoteConfiguration(policy) {
  const missing = [];
  for (const key of ["requestsPerDay", "requestsPerMonth", "tokensPerDay", "tokensPerMonth", "usdPerRequest", "usdPerDay", "usdPerMonth"]) {
    if (!(policy[key] > 0)) missing.push(key);
  }
  if (missing.length) {
    throw new SpendingLimitError(
      "REMOTE_BUDGET_NOT_CONFIGURED",
      `Remote LLM is opt-in but its hard budgets are not fully configured (${missing.join(", ")}). No request was sent.`
    );
  }
}

/**
 * When enough of the oldest requests have left the rolling window for this one
 * to fit. Null means it is over the limit on its own, so waiting cannot help.
 */
function windowResetAt(rows, windowMs, fits) {
  const remaining = [...rows].sort((a, b) => Date.parse(a.createdAt) - Date.parse(b.createdAt));
  while (remaining.length > 0) {
    const expired = remaining.shift();
    if (fits(remaining)) return Date.parse(expired.createdAt) + windowMs + 1;
  }
  return null;
}

function checkLimits(policy, rows, reservation, local) {
  if (local) return;
  const remoteRows = rows.filter((row) => row.local !== true);
  const day = recentRequests({ requests: remoteRows }, reservation.nowMs, DAY_MS);
  const month = recentRequests({ requests: remoteRows }, reservation.nowMs, MONTH_MS);
  const requests = (window) => window.length + 1;
  const tokens = (window) => sumTokens([...window, reservation]);
  const usd = (window) => sumCost(window) + Number(reservation.estimatedUsd || 0);
  const checks = [
    [day, DAY_MS, requests, policy.requestsPerDay, "REQUEST_DAY_LIMIT", "daily request"],
    [month, MONTH_MS, requests, policy.requestsPerMonth, "REQUEST_MONTH_LIMIT", "monthly request"],
    [day, DAY_MS, tokens, policy.tokensPerDay, "TOKEN_DAY_LIMIT", "daily token"],
    [month, MONTH_MS, tokens, policy.tokensPerMonth, "TOKEN_MONTH_LIMIT", "monthly token"],
    [day, DAY_MS, usd, policy.usdPerDay + 1e-12, "USD_DAY_LIMIT", "daily USD"],
    [month, MONTH_MS, usd, policy.usdPerMonth + 1e-12, "USD_MONTH_LIMIT", "monthly USD"]
  ];
  for (const [window, windowMs, used, limit, code, label] of checks) {
    if (used(window) <= limit) continue;
    throw new SpendingLimitError(code, `The ${label} hard budget would be exceeded; no request was sent.`, {
      resetAt: windowResetAt(window, windowMs, (remaining) => used(remaining) <= limit)
    });
  }
}

export class SpendingReservation {
  constructor(guard, record) {
    this.guard = guard;
    this.record = record;
    this.id = record.id;
    this.outputTokens = record.reservedOutputTokens;
    this.inputTokens = record.reservedInputTokens;
    this.estimatedUsd = record.estimatedUsd;
    this.local = record.local;
    this.capped = record.capped;
    this.settled = false;
  }

  async complete(usage = {}) {
    if (this.settled) return null;
    this.settled = true;
    return this.guard._settle(this, usage, null);
  }

  async fail(error) {
    if (this.settled) return null;
    this.settled = true;
    return this.guard._settle(this, {}, error);
  }
}

export class SpendingGuard {
  constructor({ env = process.env, ledger = null, ledgerPath = null, now = () => Date.now() } = {}) {
    this.env = env;
    this.now = now;
    this.ledger = ledger || new JsonSpendingLedger(ledgerPath || defaultLedgerPath(env));
  }

  async authorize({
    messages = [],
    maxTokens = null,
    task = "general",
    provider = "unknown",
    model = "unknown",
    baseUrl = "",
    vision = false,
    spendingGuard = null
  } = {}) {
    // Accepting a guard here is intentionally not supported; callers inject it
    // into the guard/fetch wrapper instead. This prevents accidental bypasses.
    void spendingGuard;
    const policy = spendingPolicy(this.env);
    const local = isLoopbackModelUrl(baseUrl);
    const hasImage = vision || containsImageContent(messages);
    const tier = taskTier(task, hasImage);
    if (policy.emergencyStop) {
      throw new SpendingLimitError("SPENDING_EMERGENCY_STOP", "Emergency stop is active; no model request was sent.");
    }
    if (!local && !policy.remoteEnabled) {
      throw new SpendingLimitError("REMOTE_LLM_DISABLED", "Remote model requests are disabled by default. Local deterministic tools remain available.");
    }
    if (!local) assertRemoteConfiguration(policy);
    if (hasImage && !policy.visionEnabled) {
      throw new SpendingLimitError("VISION_DISABLED", "Vision/model image requests are disabled; use local OCR or explicit vision opt-in.");
    }
    if (tier === "frontier" && !local && !policy.frontierEnabled) {
      throw new SpendingLimitError("FRONTIER_DISABLED", "Frontier/complex remote routing requires separate explicit opt-in.");
    }

    const inputTokens = estimateInputTokens(messages);
    const inputCap = local ? SPENDING_ABSOLUTE_LIMITS.inputTokensPerRequest : policy.maxInputTokens;
    if (inputTokens > inputCap) {
      throw new SpendingLimitError("INPUT_TOKEN_LIMIT", `Estimated input ${inputTokens} exceeds the ${inputCap}-token request cap; no request was sent.`);
    }
    const requested = maxTokens === null || maxTokens === undefined ? TIER_OUTPUT_DEFAULTS[tier] : Number(maxTokens);
    if (!Number.isFinite(requested) || requested < 0 || !Number.isInteger(requested)) {
      throw new SpendingLimitError("OUTPUT_TOKEN_LIMIT", "maxTokens must be a non-negative integer.");
    }
    if (requested > SPENDING_ABSOLUTE_LIMITS.outputTokensPerRequest) {
      throw new SpendingLimitError("OUTPUT_TOKEN_LIMIT", `maxTokens exceeds the absolute ${SPENDING_ABSOLUTE_LIMITS.outputTokensPerRequest}-token ceiling.`);
    }
    const policyCap = local ? SPENDING_ABSOLUTE_LIMITS.outputTokensPerRequest : policy.maxOutputTokens;
    const outputTokens = Math.min(requested, policyCap, TIER_OUTPUT_CAPS[tier]);
    if (tier === "embedding" && outputTokens !== 0) {
      throw new SpendingLimitError("OUTPUT_TOKEN_LIMIT", "Embedding requests cannot request generated output tokens.");
    }
    const estimatedUsd = local ? 0 : estimatedCostUsd(model, { input: inputTokens, output: outputTokens });
    if (!local && estimatedUsd > policy.usdPerRequest + 1e-12) {
      throw new SpendingLimitError("USD_REQUEST_LIMIT", "Estimated request cost exceeds the per-request hard budget; no request was sent.");
    }

    const nowMs = this.now();
    const record = {
      id: `spend_${crypto.randomBytes(8).toString("hex")}`,
      createdAt: new Date(nowMs).toISOString(),
      nowMs,
      provider: String(provider || "unknown").slice(0, 80),
      model: String(model || "unknown").slice(0, 160),
      task: String(task || "general").slice(0, 80),
      tier,
      local,
      reservedInputTokens: inputTokens,
      reservedOutputTokens: outputTokens,
      reservedTokens: inputTokens + outputTokens,
      accountingTokens: inputTokens + outputTokens,
      estimatedUsd,
      accountingUsd: estimatedUsd,
      capped: outputTokens < requested,
      status: "reserved",
      usageReported: false,
      error: null,
      completedAt: null
    };

    await this.ledger.transaction((state) => {
      if (policy.emergencyStop || state.emergencyStop.stopped || booleanValue(this.env.JARVIS_SPENDING_EMERGENCY_STOP, false)) {
        throw new SpendingLimitError("SPENDING_EMERGENCY_STOP", "Emergency stop is active; no model request was sent.");
      }
      const rows = state.requests;
      checkLimits(policy, rows, record, local);
      state.requests = pruneLedger([...rows, record], nowMs);
    });
    return new SpendingReservation(this, record);
  }

  async _settle(reservation, usage, error) {
    const source = reservation.record;
    const normalized = normalizeUsage(usage);
    const reported = normalized.reported && !error;
    let input = reported && normalized.input !== null ? normalized.input : source.reservedInputTokens;
    let output = reported && normalized.output !== null ? normalized.output : source.reservedOutputTokens;
    let total = normalized.total;
    if (reported && total !== null) {
      // If a provider supplies only a total, retain a conservative input
      // estimate and assign the remainder to output for accounting.
      if (normalized.input === null && normalized.output === null) {
        input = Math.min(source.reservedInputTokens, total);
        output = Math.max(0, total - input);
      }
      total = Math.max(total, input + output);
    } else {
      total = input + output;
    }
    const accountingTokens = Math.max(source.reservedTokens, total, input + output);
    const accountingUsd = source.local ? 0 : Math.max(
      source.estimatedUsd,
      estimatedCostUsd(source.model, { input, output, cacheRead: normalized.cacheRead })
    );
    const nowMs = this.now();
    return this.ledger.transaction((state) => {
      const row = state.requests.find((candidate) => candidate.id === source.id);
      if (!row) throw new SpendingLimitError("SPENDING_LEDGER_INVALID", "Spending reservation disappeared; future requests are blocked.");
      Object.assign(row, {
        status: error ? "failed" : "completed",
        inputTokens: input,
        outputTokens: output,
        totalTokens: total,
        accountingTokens,
        accountingUsd,
        usageReported: reported,
        error: error ? String(error?.message || error).slice(0, 300) : null,
        completedAt: new Date(nowMs).toISOString()
      });
      delete row.nowMs;
      const policy = spendingPolicy(this.env);
      const remoteState = { requests: state.requests.filter((row) => row.local !== true) };
      const day = recentRequests(remoteState, nowMs, DAY_MS);
      const month = recentRequests(remoteState, nowMs, MONTH_MS);
      const exceeded = !source.local && (
        sumTokens(day) > policy.tokensPerDay || sumTokens(month) > policy.tokensPerMonth ||
        sumCost(day) > policy.usdPerDay + 1e-12 || sumCost(month) > policy.usdPerMonth + 1e-12
      );
      if (exceeded) {
        state.emergencyStop = {
          stopped: true,
          reason: "Reported/estimated usage crossed a hard budget; automatic stop engaged.",
          at: new Date(nowMs).toISOString()
        };
      }
      return {
        id: row.id,
        status: row.status,
        local: row.local,
        inputTokens: row.inputTokens,
        outputTokens: row.outputTokens,
        totalTokens: row.totalTokens,
        accountingTokens: row.accountingTokens,
        estimatedUsd: row.estimatedUsd,
        accountingUsd: row.accountingUsd,
        usageReported: row.usageReported,
        emergencyStop: state.emergencyStop.stopped,
        capped: row.capped
      };
    });
  }

  async setEmergencyStop(stopped, reason = "") {
    const value = stopped === true;
    return this.ledger.transaction((state) => {
      state.emergencyStop = {
        stopped: value,
        reason: String(reason || (value ? "Operator emergency stop" : "Operator explicitly resumed remote requests")).slice(0, 300),
        at: new Date(this.now()).toISOString()
      };
      return this._statusFromState(state, spendingPolicy(this.env));
    });
  }

  _statusFromState(state, policy = spendingPolicy(this.env)) {
    const nowMs = this.now();
    const remoteState = { requests: state.requests.filter((row) => row.local !== true) };
    const day = recentRequests(remoteState, nowMs, DAY_MS);
    const month = recentRequests(remoteState, nowMs, MONTH_MS);
    const spentDaily = sumCost(day);
    const spentMonthly = sumCost(month);
    const tokensDaily = sumTokens(day);
    const tokensMonthly = sumTokens(month);
    return {
      remoteEnabled: policy.remoteEnabled,
      localLedger: true,
      emergencyStop: state.emergencyStop.stopped || policy.emergencyStop,
      emergencyReason: state.emergencyStop.reason || (policy.emergencyStop ? "JARVIS_SPENDING_EMERGENCY_STOP" : ""),
      requestsDaily: day.length,
      requestsMonthly: month.length,
      tokensDaily,
      tokensMonthly,
      spentDaily: Number(spentDaily.toFixed(6)),
      spentMonthly: Number(spentMonthly.toFixed(6)),
      capsEnabled: policy.capsEnabled !== false,
      limits: {
        requestsPerDay: policy.requestsPerDay === Infinity ? null : policy.requestsPerDay,
        requestsPerMonth: policy.requestsPerMonth === Infinity ? null : policy.requestsPerMonth,
        tokensPerDay: policy.tokensPerDay === Infinity ? null : policy.tokensPerDay,
        tokensPerMonth: policy.tokensPerMonth === Infinity ? null : policy.tokensPerMonth,
        usdPerRequest: policy.usdPerRequest,
        usdPerDay: policy.usdPerDay === Infinity ? null : policy.usdPerDay,
        usdPerMonth: policy.usdPerMonth === Infinity ? null : policy.usdPerMonth,
        maxInputTokens: policy.maxInputTokens,
        maxOutputTokens: policy.maxOutputTokens,
        visionEnabled: policy.visionEnabled,
        frontierEnabled: policy.frontierEnabled
      },
      remaining: {
        requestsDaily: policy.requestsPerDay === Infinity ? null : Math.max(0, policy.requestsPerDay - day.length),
        requestsMonthly: policy.requestsPerMonth === Infinity ? null : Math.max(0, policy.requestsPerMonth - month.length),
        tokensDaily: policy.tokensPerDay === Infinity ? null : Math.max(0, policy.tokensPerDay - tokensDaily),
        tokensMonthly: policy.tokensPerMonth === Infinity ? null : Math.max(0, policy.tokensPerMonth - tokensMonthly),
        usdDaily: policy.usdPerDay === Infinity ? null : Number(Math.max(0, policy.usdPerDay - spentDaily).toFixed(6)),
        usdMonthly: policy.usdPerMonth === Infinity ? null : Number(Math.max(0, policy.usdPerMonth - spentMonthly).toFixed(6))
      },
      note: "Local accounting only; not an Arena/provider balance or invoice. Multiple isolated serverless filesystems are not a global cap."
    };
  }

  async status() {
    const state = await this.ledger.snapshot();
    return this._statusFromState(state);
  }
}

// Isolate both the environment object and ledger path. Two routers constructed
// with different env objects must never inherit each other's opt-in policy.
let guardCache = new WeakMap();
export function getSpendingGuard(env = process.env) {
  const scope = env && typeof env === "object" ? env : process.env;
  const ledgerPath = defaultLedgerPath(scope);
  let byPath = guardCache.get(scope);
  if (!byPath) {
    byPath = new Map();
    guardCache.set(scope, byPath);
  }
  if (!byPath.has(ledgerPath)) {
    byPath.set(ledgerPath, new SpendingGuard({ env: scope, ledgerPath }));
  }
  return byPath.get(ledgerPath);
}

export function clearSpendingGuardCacheForTests() {
  guardCache = new WeakMap();
}

function parseRequestBody(body) {
  if (body === undefined || body === null || body === "") return {};
  if (typeof body === "object" && !Array.isArray(body)) {
    const prototype = Object.getPrototypeOf(body);
    if (prototype === Object.prototype || prototype === null) return body;
  }
  if (typeof body === "string") {
    try {
      const parsed = JSON.parse(body);
      if (parsed && typeof parsed === "object" && !Array.isArray(parsed) &&
          (Object.getPrototypeOf(parsed) === Object.prototype || Object.getPrototypeOf(parsed) === null)) {
        return parsed;
      }
    } catch { /* fail closed below */ }
  }
  throw new SpendingLimitError("INVALID_MODEL_REQUEST", "LLM request body must be a JSON object; no request was sent.");
}

function modelRequestUrl(url, baseUrl) {
  let actual;
  try { actual = new URL(String(url || "")); } catch {
    throw new SpendingLimitError("INVALID_MODEL_URL", "Model request URL is invalid; no request was sent.");
  }
  if (!['http:', 'https:'].includes(actual.protocol)) {
    throw new SpendingLimitError("INVALID_MODEL_URL", "Model requests require HTTP(S); no request was sent.");
  }
  if (baseUrl) {
    let configured;
    try { configured = new URL(String(baseUrl)); } catch {
      throw new SpendingLimitError("INVALID_MODEL_URL", "Configured model base URL is invalid; no request was sent.");
    }
    // A loopback base URL must not be used to relabel a different remote
    // origin as free local inference (and vice versa).
    if (configured.origin !== actual.origin) {
      throw new SpendingLimitError("MODEL_URL_MISMATCH", "Model request origin does not match its configured base URL; no request was sent.");
    }
  }
  return actual;
}

function inferProvider(url, body, context) {
  if (context.provider) return String(context.provider);
  const value = String(url || "").toLowerCase();
  if (value.includes("anthropic")) return "anthropic";
  if (value.includes("generativelanguage") || value.includes("google")) return "gemini";
  if (value.includes("openrouter")) return "openrouter";
  if (value.includes("api.openai.com") || isLoopbackModelUrl(url)) return "openai";
  return "unknown";
}

function inferModel(url, body, context) {
  if (context.model) return String(context.model);
  if (body.model) return String(body.model);
  const match = String(url || "").match(/\/models\/([^/:?]+)/i);
  return match ? decodeURIComponent(match[1]) : "";
}

export function assertExplicitRoute(provider, model) {
  if (!String(provider || "").trim() || String(provider) === "unknown") {
    throw new SpendingLimitError("PROVIDER_NOT_EXPLICIT", "An explicit model provider is required; no request was sent.");
  }
  if (typeof model !== "string" || !model.trim()) {
    throw new SpendingLimitError("MODEL_NOT_EXPLICIT", "An explicit model ID is required; no request was sent.");
  }
}

function responseUsage(data) {
  return data?.usage || data?.usageMetadata || data?.message?.usage ||
    data?.message_delta?.usage || data?.response?.usage || {};
}

function streamPayloadUsage(payload, depth = 0) {
  if (!payload || typeof payload !== "object" || depth > 4) return null;
  const direct = responseUsage(payload);
  if (normalizeUsage(direct).reported) return direct;
  for (const key of ["delta", "message", "message_delta", "response", "data", "chunk"]) {
    const nested = streamPayloadUsage(payload[key], depth + 1);
    if (nested) return nested;
  }
  return null;
}

/**
 * Observe SSE/JSON-stream chunks without consuming them for the caller. If a
 * provider emits usage, settle from it; otherwise the original reservation
 * remains the accounting floor. An unread/aborted stream therefore cannot
 * make a remote request look free.
 */
function observeStreamingResponse(response, reservation) {
  if (!response.body || typeof response.body.getReader !== "function") {
    return reservation.complete({}).then(() => response);
  }
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let pending = "";
  let usage = null;
  let settled = false;
  let terminalSeen = false;

  const inspectLine = (line) => {
    const trimmed = line.trim();
    const data = trimmed.startsWith("data:") ? trimmed.slice(5).trim() : trimmed;
    if (data === "[DONE]") {
      terminalSeen = true;
      return;
    }
    if (!data) return;
    try {
      const found = streamPayloadUsage(JSON.parse(data));
      if (found) usage = found;
    } catch { /* keep-alives, comments, and partial events are not usage */ }
  };
  const inspect = (text, final = false) => {
    pending += text;
    const lines = pending.split(/\r?\n/);
    pending = lines.pop() || "";
    for (const line of lines) inspectLine(line);
    if (final) {
      inspectLine(pending);
      pending = "";
    } else if (pending.length > 131_072) {
      // Bound memory on a malformed/never-ending line. Missing usage is
      // deliberately accounted at the reservation floor below.
      pending = pending.slice(-65_536);
    }
  };

  const settle = async (error = null) => {
    if (settled) return;
    settled = true;
    if (error) await reservation.fail(error);
    else await reservation.complete(usage || {});
  };

  const body = new ReadableStream({
    async pull(controller) {
      try {
        const { done, value } = await reader.read();
        if (done) {
          inspect(decoder.decode(), true);
          await settle();
          controller.close();
          return;
        }
        inspect(decoder.decode(value, { stream: true }));
        controller.enqueue(value);
        // Several legacy adapters return as soon as they parse [DONE],
        // without reading to EOF. Settle here so that early return cannot
        // leave a permanently reserved (or unaccounted) request.
        if (terminalSeen) await settle();
      } catch (error) {
        try { await settle(error); } catch (settlementError) {
          controller.error(settlementError);
          return;
        }
        controller.error(error);
      }
    },
    async cancel(reason) {
      const error = reason instanceof Error ? reason : new Error("Model stream was cancelled");
      try { await reader.cancel(reason); } finally { await settle(error); }
    }
  });
  const headers = new Headers(response.headers);
  headers.delete("content-length");
  return new Response(body, {
    status: response.status,
    statusText: response.statusText,
    headers
  });
}

/**
 * Fetch wrapper for the legacy provider classes. It reserves budget before
 * fetch, rewrites generation limits to the authorized amount, and settles from
 * a cloned non-streaming response. Streaming responses are observed through
 * completion/cancellation and retain their full reservation as a cost floor.
 */
export async function guardedFetch(url, options = {}, context = {}) {
  const guard = context.spendingGuard || getSpendingGuard(context.env || process.env);
  const body = parseRequestBody(options.body);
  const actualUrl = modelRequestUrl(url, context.baseUrl);
  const generation = body.generationConfig || {};
  const requestedMax = body.max_tokens ?? body.maxOutputTokens ?? generation.maxOutputTokens ?? context.maxTokens ?? null;
  const task = context.task || body.taskType || "general";
  const model = inferModel(url, body, context);
  const baseUrl = context.baseUrl || actualUrl.origin;
  const provider = inferProvider(url, body, context);
  assertExplicitRoute(provider, model);
  const streaming = body.stream === true || /streamGenerateContent|alt=sse/i.test(String(url || ""));
  const accountingMessages = [
    ...(Array.isArray(body.messages) ? body.messages : []),
    ...(Array.isArray(body.contents) ? body.contents : []),
    ...(body.system ? [{ role: "system", content: body.system }] : []),
    ...(body.systemInstruction ? [{ role: "system", content: body.systemInstruction }] : []),
    ...(body.input !== undefined ? [{ role: "user", content: body.input }] : [])
  ];
  const reservation = await guard.authorize({
    messages: accountingMessages,
    maxTokens: requestedMax,
    task,
    provider,
    model,
    baseUrl,
    vision: context.vision === true
  });

  // Never follow a model endpoint redirect: a local URL could otherwise
  // redirect to a paid remote origin after the local/remote decision.
  let fetchOptions = { ...options, redirect: "error" };
  const geminiStyle = provider === "gemini" || provider === "google" || Boolean(body.contents || body.generationConfig);
  const needsLimitRewrite = requestedMax !== null || reservation.capped ||
    (reservation.outputTokens > 0 && (geminiStyle || body.messages || body.model));
  if (needsLimitRewrite) {
    const rewritten = { ...body };
    if (Object.hasOwn(rewritten, "max_tokens") || (!geminiStyle && reservation.outputTokens > 0)) {
      rewritten.max_tokens = reservation.outputTokens;
    }
    if (Object.hasOwn(rewritten, "maxOutputTokens")) rewritten.maxOutputTokens = reservation.outputTokens;
    if (geminiStyle && reservation.outputTokens > 0) {
      rewritten.generationConfig = {
        ...(rewritten.generationConfig || {}),
        maxOutputTokens: reservation.outputTokens
      };
    }
    fetchOptions = { ...fetchOptions, body: JSON.stringify(rewritten) };
  }

  let response;
  try {
    response = await fetch(url, fetchOptions);
  } catch (error) {
    await reservation.fail(error);
    throw error;
  }

  if (response?.ok === false) {
    await reservation.fail(new Error(`Provider HTTP ${response.status || "error"}`));
    return response;
  }
  if (streaming) {
    // The reservation stays open until the caller consumes, aborts, or
    // cancels the stream. An unread stream therefore remains fully reserved.
    return observeStreamingResponse(response, reservation);
  }
  if (typeof response?.clone !== "function") {
    await reservation.complete({});
    return response;
  }

  let data = null;
  let timer;
  try {
    const clone = response.clone();
    data = await Promise.race([
      clone.json().catch(() => null),
      new Promise((resolve) => { timer = setTimeout(() => resolve(null), 2000); })
    ]);
  } finally {
    if (timer) clearTimeout(timer);
  }
  await reservation.complete(responseUsage(data));
  return response;
}
