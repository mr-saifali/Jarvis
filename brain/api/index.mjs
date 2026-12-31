import {catalog} from '../src/automation-library.mjs';
/**
 * MARCUS Brain Serverless & HTTP API Handler
 * Runs both as Vercel Serverless Function (/api/index.mjs) and inside src/server.mjs
 */
import { createStoreFromEnv, defaultSimulatorDevice, makeId } from "../src/store.mjs";
import crypto from "node:crypto";
import {
  approveCommand,
  cancelCommand,
  dispatchCommand,
  dispatchAgentCommand,
  evaluateRules,
  resolveTargetDevice,
  tickScheduler
} from "../src/engine.mjs";
import { assistantPlan } from "../src/assistant.mjs";
import { planCommand, planHasSensitiveActions } from "../src/planner.mjs";
// Merged PR #13: multi-provider router, MemoryEngine, ContextBuilder, AgentLoop
import { getRouter } from "../src/llm/provider-router.mjs";
import { MemoryEngine, MEMORY_TYPES } from "../src/memory/memory-engine.mjs";
import { ContextBuilder } from "../src/context/context-builder.mjs";
// Marcus X base: memory API, chat sessions, proactive, perception, skills, LLM facade
import { remember, forget, memorySummary } from "../src/memory/index.mjs";
import { chat } from "../src/chat/index.mjs";
import { routeAndExecute, detectIntent } from "../src/chat/action-router.mjs";
import { DUPLICATE_WINDOW_MS, isNoiseNotification, purgeExpiredNotifications } from "../src/notification-filter.mjs";
import { createGoal, tickProactive, dailyBriefing2 } from "../src/proactive/index.mjs";
import { describeScreen, summarizeScreen } from "../src/perception/index.mjs";
import { listSkillManifests, registerSkill, executeSkill } from "../src/skills/registry.mjs";
import { maskedConfig, budgetStatus, llmConfig, sanitizedBaseUrl } from "../src/llm/index.mjs";
import { getSpendingGuard, SpendingLimitError } from "../src/llm/spending-guard.mjs";
import { listAbilities, abilitySummary, getAbility, validateAbilityCatalog } from "../src/abilities/catalog.mjs";
import { getExpansionCapabilities, expansionCapabilitySummary, validateExpansionCatalog } from "../src/capabilities/expansion.mjs";
import { sanitizeOperatorProfile } from "../src/persona/marcus-persona.mjs";
import { createDownloadGate } from "../src/download-gate.mjs";
import {
  createDeviceAutomation,
  listDeviceAutomations,
  setDeviceAutomationEnabled,
  deleteDeviceAutomation
} from "../src/device-automation.mjs";
import {
  runEphemeralTerminal,
  sandboxProviderStatus
} from "../src/sandbox/terminal.mjs";
import { createGithubAgent } from "../src/github/github-agent.mjs";
import { createCloudDeck } from "../src/cloud/deck.mjs";
import { failureHint } from "../src/llm/failure-hints.mjs";

// Optional subsystems load only when their routes are hit. The phone uses a
// small core of endpoints, so Vercel cold starts avoid ~3k lines of browser,
// inspect, skill-catalog and code-intelligence modules on every invocation.
const lazyModules = new Map();
function load(specifier) {
  if (!lazyModules.has(specifier)) lazyModules.set(specifier, import(specifier));
  return lazyModules.get(specifier);
}

// Deploy verification ke liye — /api/health (public) ye version dikhata hai.
const BRAIN_VERSION = "1.2.0";

const APK_DIRECT_URL =
  process.env.JARVIS_APK_URL ||
  "https://github.com/mr-saifali/Jarvis/releases/download/latest/jarvis-agent.apk";
const APK_FALLBACK_URL = "https://github.com/mr-saifali/Jarvis/releases";

/** Secret-free summary of JARVIS_DEVICE_TOKENS used by /api/health and Pair now preflight. */
function devicePairingHealth() {
  const parsed = parseDeviceTokenMap(process.env.JARVIS_DEVICE_TOKENS || "");
  if (!parsed.devices) {
    return {configured: false, valid: false, reason: parsed.status};
  }
  const deviceCount = Object.keys(parsed.devices).length;
  return {configured: deviceCount > 0, valid: true, reason: deviceCount > 0 ? "ok" : "empty", deviceCount};
}

function sendJson(res, status, payload) {
  res.statusCode = status;
  res.setHeader("Content-Type", "application/json; charset=utf-8");
  res.setHeader("Cache-Control", "no-store");
  res.setHeader("Access-Control-Allow-Methods", "GET,POST,PATCH,DELETE,OPTIONS");
  res.setHeader("Access-Control-Allow-Headers", "Content-Type,Authorization,X-Jarvis-Token");
  res.end(JSON.stringify(payload));
}

function sendModelError(res, error, fallbackStatus = 502) {
  const spending = error instanceof SpendingLimitError || error?.name === "SpendingLimitError";
  const status = spending ? 503 : fallbackStatus;
  return sendJson(res, status, {
    ok: false,
    error: spending || status < 500 ? String(error?.message || error) : "Model request could not be completed.",
    ...(error?.code ? { code: error.code } : {})
  });
}

function skillPayload(result, extra = {}) {
  const error = result?.error || (result?.ok === false ? (result.message || "Skill execution failed") : "");
  return {
    ...extra,
    ok: !error,
    status: error ? "failed" : "completed",
    ...(error ? { error: String(error) } : {}),
    result
  };
}

async function readBody(req, maxBytes = 0) {
  const checkSize = (size) => {
    if (maxBytes > 0 && size > maxBytes) {
      throw Object.assign(new Error("Request body is too large."), { status: 413, code: "BODY_TOO_LARGE" });
    }
  };
  if (req.body && typeof req.body === "object") {
    checkSize(Buffer.byteLength(JSON.stringify(req.body), "utf8"));
    return req.body;
  }
  if (typeof req.body === "string") {
    checkSize(Buffer.byteLength(req.body, "utf8"));
    try {
      return JSON.parse(req.body);
    } catch {
      return {};
    }
  }
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    const buffer = typeof chunk === "string" ? Buffer.from(chunk) : chunk;
    size += buffer.length;
    checkSize(size);
    chunks.push(buffer);
  }
  const raw = Buffer.concat(chunks).toString("utf8").trim();
  if (!raw) return {};
  try {
    return JSON.parse(raw);
  } catch {
    return {};
  }
}

const deviceRoutes = new Set(["/api/devices/register", "/api/devices/heartbeat", "/api/commands/poll", "/api/commands/ack"]);

// Vercel's secret editors (and phone clipboards) routinely add a UTF-8 BOM,
// smart quotes copied from chat apps, or a stray newline. None of those change
// the requested bytes, so normalise them before parsing instead of failing closed
// with an opaque 401 that blames the user's Device ID.
function normalizeDeviceTokenMapText(raw) {
  let text = typeof raw === "string" ? raw : "";
  text = text.replace(/^\uFEFF/, "").trim();
  if (!text) return "{}";
  // Smart quotes/apostrophes -> ASCII JSON quotes.
  text = text.replace(/[\u201C\u201D\u201E\u201F\u2033]/g, '"').replace(/[\u2018\u2019]/g, "'");
  // Allow an accidentally pasted env line: JARVIS_DEVICE_TOKENS={"id":"token"}.
  text = text.replace(/^(?:export\s+)?JARVIS_DEVICE_TOKENS\s*=\s*/i, "").trim();
  // Some containers show a wrapping pair of quotes around the whole value.
  if (/^"[\s\S]*"$/.test(text) && !/^\{\s*"/.test(text)) {
    try { const inner = JSON.parse(text); if (typeof inner === "string") text = inner.trim(); } catch {}
  }
  return text;
}

function parseDeviceTokenMap(raw) {
  const text = normalizeDeviceTokenMapText(raw);
  let devices;
  try {
    devices = JSON.parse(text);
    // Some secret editors serialize the whole JSON map as a JSON string.
    if (typeof devices === "string") devices = JSON.parse(devices.trim());
  } catch {
    return {devices: null, status: "invalid_json"};
  }
  if (!devices || typeof devices !== "object" || Array.isArray(devices)) return {devices: null, status: "not_object"};
  return {devices, status: "ok"};
}

function deviceIdentity(req) {
  const token = req.headers["x-jarvis-token"];
  if (!token) return null;
  const {devices} = parseDeviceTokenMap(process.env.JARVIS_DEVICE_TOKENS || "{}");
  if (!devices) return null;
  const matches = Object.entries(devices)
    .filter(([, secret]) => safeEqualString(secret, token));
  return matches.length === 1 && !["sim-pixel-9", "auto"].includes(matches[0][0]) ? matches[0][0] : null;
}

// Explains *why* a registration was rejected without echoing any secret. Sent only
// on device routes, only as a short machine code the app maps to a human hint.
function deviceAuthFailureCode(req) {
  const token = req.headers["x-jarvis-token"];
  if (!token) return "TOKEN_HEADER_MISSING";
  const parsed = parseDeviceTokenMap(process.env.JARVIS_DEVICE_TOKENS || "{}");
  if (!parsed.devices) return parsed.status === "not_object" ? "DEVICE_TOKENS_NOT_OBJECT" : "DEVICE_TOKENS_INVALID_JSON";
  const entries = Object.entries(parsed.devices);
  if (entries.length === 0) return "DEVICE_TOKENS_EMPTY";
  const matchingToken = entries.filter(([, secret]) => safeEqualString(secret, token));
  if (matchingToken.length === 0) return "TOKEN_NOT_IN_MAP";
  if (matchingToken.length > 1) return "TOKEN_DUPLICATED_IN_MAP";
  if (["sim-pixel-9", "auto"].includes(matchingToken[0][0])) return "RESERVED_DEVICE_ID";
  return "DEVICE_ID_MISMATCH";
}
function publicSettings({confirm_sensitive_actions, timezone, llm_config = {}, operator_profile = {}}) {
  const {enabled, provider, model, baseUrl, apiKey} = llm_config;
  return {
    confirm_sensitive_actions,
    timezone,
    operator_profile: sanitizeOperatorProfile(operator_profile),
    llm_config: {enabled, provider, model, baseUrl: sanitizedBaseUrl(baseUrl), apiKey: apiKey ? "••••••••" : ""}
  };
}
async function claimCommands(store, id) {
  const claimed = [];
  for (const cmd of await store.listPendingCommandsForDevice(id)) {
    const actions = Array.isArray(cmd.actions) ? cmd.actions : [];
    // A queued label alone is not proof of consent. Sensitive device steps need
    // the approval marker written by approveCommand before they can be claimed.
    if (planHasSensitiveActions(actions) && !actions.every((action) => action.approved === true)) continue;
    const row = await store.updateCommand(cmd.id, {status: "executing"}, "queued");
    if (row) claimed.push(row);
  }
  return claimed;
}

// ---------- Auth helpers (crypto.scrypt + HMAC tokens) ----------
// Fail-closed: there is NO fallback signing secret. If JARVIS_AUTH_SECRET is
// missing or too short, account token issuance/verification is disabled until
// the owner configures a strong secret. This prevents forged tokens.
const MIN_AUTH_SECRET_LENGTH = 32;

function authSecret() {
  const secret = process.env.JARVIS_AUTH_SECRET;
  if (typeof secret !== "string" || secret.length < MIN_AUTH_SECRET_LENGTH) return null;
  return secret;
}

// Constant-time comparison that never throws on mismatched lengths or bad hex.
function safeEqualString(a, b) {
  if (typeof a !== "string" || typeof b !== "string") return false;
  const left = Buffer.from(a, "utf8");
  const right = Buffer.from(b, "utf8");
  if (left.length !== right.length) {
    // Still burn a comparison on equal-length buffers for a stable path.
    crypto.timingSafeEqual(right, right);
    return false;
  }
  return crypto.timingSafeEqual(left, right);
}

function hashPassword(password) {
  const salt = crypto.randomBytes(16).toString("hex");
  const hash = crypto.scryptSync(password, salt, 64).toString("hex");
  return `${salt}:${hash}`;
}

function verifyPassword(password, stored) {
  if (typeof stored !== "string") return false;
  const [salt, hash] = stored.split(":");
  if (!salt || !hash) return false;
  const verify = crypto.scryptSync(password, salt, 64).toString("hex");
  return safeEqualString(hash, verify);
}

function createAuthToken(userId) {
  const secret = authSecret();
  if (!secret) return null;
  const payload = { uid: userId, iat: Date.now(), exp: Date.now() + 7 * 24 * 60 * 60 * 1000 };
  const data = Buffer.from(JSON.stringify(payload)).toString("base64url");
  const sig = crypto.createHmac("sha256", secret).update(data).digest("base64url");
  return `${data}.${sig}`;
}

function verifyAuthToken(token) {
  if (typeof token !== "string" || !token) return null;
  const secret = authSecret();
  if (!secret) return null;
  const parts = token.split(".");
  if (parts.length !== 2) return null;
  const [data, sig] = parts;
  if (!data || !sig) return null;
  const expected = crypto.createHmac("sha256", secret).update(data).digest("base64url");
  if (!safeEqualString(sig, expected)) return null;
  try {
    const payload = JSON.parse(Buffer.from(data, "base64url").toString());
    if (!payload.exp || payload.exp < Date.now()) return null;
    return payload.uid;
  } catch { return null; }
}

// Local user fallback (when Supabase jarvis_users table is missing)
import fs from "node:fs";
import path from "node:path";
const LOCAL_USERS_PATH = () => process.env.JARVIS_LOCAL_USERS_PATH || path.resolve(process.cwd(), "brain/data/users.json");
function readLocalUsers() {
  try { return JSON.parse(fs.readFileSync(LOCAL_USERS_PATH(), "utf8")); } catch { return []; }
}
function writeLocalUsers(users) {
  try {
    const file = LOCAL_USERS_PATH();
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, JSON.stringify(users, null, 2));
    // Hashed credentials live here; keep it owner-readable only.
    try { fs.chmodSync(file, 0o600); } catch {}
  } catch {}
}
async function findUserByEmail(store, email) {
  try { const u = await store.getUserByEmail(email); if (u) return u; } catch {}
  return readLocalUsers().find(u => u.email === email) || null;
}
async function findUserById(store, id) {
  try { const u = await store.getUserById(id); if (u) return u; } catch {}
  return readLocalUsers().find(u => u.id === id) || null;
}
async function saveUser(store, userData) {
  try { const u = await store.createUser(userData); if (u) return u; } catch {}
  const users = readLocalUsers();
  const row = { id: makeId("usr"), created_at: new Date().toISOString(), ...userData };
  users.push(row);
  writeLocalUsers(users);
  return row;
}
async function patchUser(store, id, patch) {
  try { const u = await store.updateUser(id, patch); if (u) return u; } catch {}
  const users = readLocalUsers();
  const idx = users.findIndex(u => u.id === id);
  if (idx < 0) return null;
  users[idx] = { ...users[idx], ...patch, updated_at: new Date().toISOString() };
  writeLocalUsers(users);
  return users[idx];
}

export function createApiHandler(
  storeFactory = () => createStoreFromEnv(process.env),
  {
    downloadGate = createDownloadGate(),
    sandboxEnv = process.env,
    sandboxRuntimeFactory = null,
    sandboxNow = () => Date.now(),
    capabilityEnv = process.env,
    capabilityVerification = {},
    codeEnv = process.env,
    codeIntelligenceFactory = null,
    githubEnv = process.env,
    githubFetch = globalThis.fetch
  } = {}
) {
  // Lazy construction keeps existing deployments default-deny and lets tests
  // inject an isolated repository without changing process-wide environment.
  let codeIntelligence = null;
  let codeIntelligenceModule = null;
  const getCodeIntelligence = async () => {
    if (!codeIntelligence) {
      if (!codeIntelligenceFactory) codeIntelligenceModule ||= await load("../src/code-intelligence.mjs");
      codeIntelligence = codeIntelligenceFactory
        ? codeIntelligenceFactory(codeEnv)
        : codeIntelligenceModule.createCodeIntelligence({ env: codeEnv });
    }
    return codeIntelligence;
  };
  return async function handler(req, res) {
    const urlObj = new URL(req.url || "/", "http://localhost");
    const pathname = urlObj.pathname.replace(/\/+$/, "") || "/";
    const method = (req.method || "GET").toUpperCase();
    if (method === "OPTIONS") {
      const downloadRoute = pathname === "/api/download-access" || pathname === "/api/download-apk" || pathname === "/api/download-apk/session";
      res.statusCode = 204;
      if (!downloadRoute) res.setHeader("Access-Control-Allow-Origin", "*");
      res.setHeader("Access-Control-Allow-Methods", downloadRoute ? "GET,HEAD,POST,OPTIONS" : "GET,POST,PATCH,DELETE,OPTIONS");
      res.setHeader("Access-Control-Allow-Headers", downloadRoute ? "Content-Type" : "Content-Type,Authorization,X-Jarvis-Token");
      res.end();
      return;
    }

    const store = storeFactory();

    try {
      // Server-verified password for the only public APK download route.
      if (method === "POST" && pathname === "/api/download-access") {
        const body = await readBody(req);
        const candidate = typeof body.password === "string" ? body.password.slice(0, 256) : "";
        const result = downloadGate.verify(req, candidate);
        if (result.token) res.setHeader("Set-Cookie", downloadGate.cookie(req, result.token));
        return sendJson(res, result.status, result.body);
      }

      if (method === "GET" && pathname === "/api/download-apk/session") {
        const authorized = downloadGate.authorize(req);
        return sendJson(res, authorized ? 200 : 401, { ok: authorized });
      }

      if ((method === "GET" || method === "HEAD") && pathname === "/api/download-apk") {
        if (!downloadGate.authorize(req)) {
          return sendJson(res, 401, { ok: false, error: "Download access required." });
        }
        let targetUrl = APK_DIRECT_URL;
        try {
          const ctrl = new AbortController();
          const timer = setTimeout(() => ctrl.abort(), 3000);
          try {
            const ghRes = await fetch(
              "https://api.github.com/repos/mr-saifali/Jarvis/releases/tags/latest",
              {
                headers: { Accept: "application/vnd.github+json", "User-Agent": "jarvis-brain" },
                signal: ctrl.signal
              }
            );
            if (ghRes.ok) {
              const rel = await ghRes.json();
              const apkAsset = (rel.assets || []).find((a) => a.name?.endsWith(".apk"));
              if (apkAsset?.browser_download_url) {
                targetUrl = apkAsset.browser_download_url;
              }
            } else {
              targetUrl = APK_FALLBACK_URL;
            }
          } finally {
            clearTimeout(timer);
          }
        } catch {
          targetUrl = APK_DIRECT_URL;
        }
        res.statusCode = 302;
        res.setHeader("Location", targetUrl);
        res.setHeader("Cache-Control", "private, no-store");
        res.end();
        return;
      }

      // Health check
      if ((method === "GET" || method === "HEAD") && pathname === "/api/health") {
        const hasSupabase = Boolean(
          process.env.SUPABASE_URL &&
            (process.env.SUPABASE_SERVICE_ROLE_KEY || process.env.SUPABASE_ANON_KEY)
        );
        return sendJson(res, 200, {
          ok: true,
          service: "jarvis-brain",
          version: BRAIN_VERSION,
          marcusX: true,
          runtime: process.env.VERCEL ? "vercel" : "node",
          supabase: hasSupabase,
          storage: store.mode,
          devicePairing: devicePairingHealth(),
          chat: "/api/chat/session",
          timestamp: new Date().toISOString()
        });
      }

      // ---------------- Auth: Register (owner-controlled, NOT public signup) ----------------
      // MARCUS is a single-owner personal agent. New accounts may only be created:
      //   1) by the owner using the operator Bearer token, or
      //   2) by presenting the exact invite code in JARVIS_REGISTRATION_CODE.
      // Without one of those, registration is closed (403).
      if (method === "POST" && pathname === "/api/auth/register") {
        const regHeader = req.headers.authorization || "";
        const regBearer = regHeader.startsWith("Bearer ") ? regHeader.slice(7) : null;
        const regOperator = !!process.env.JARVIS_OPERATOR_TOKEN && safeEqualString(regBearer, process.env.JARVIS_OPERATOR_TOKEN);
        const regCode = process.env.JARVIS_REGISTRATION_CODE || "";
        const body = await readBody(req);
        const suppliedCode = typeof body.inviteCode === "string" ? body.inviteCode.slice(0, 256) : "";
        const codeOk = regCode.length > 0 && safeEqualString(suppliedCode, regCode);
        if (!regOperator && !codeOk) {
          return sendJson(res, 403, { ok: false, error: "Registration is closed. Use the owner operator token or a valid invite code." });
        }
        const secret = authSecret();
        if (!secret) {
          return sendJson(res, 503, { ok: false, error: "Account auth is not configured (set JARVIS_AUTH_SECRET, min 32 chars)." });
        }
        const email = String(body.email || "").trim().toLowerCase();
        const password = String(body.password || "");
        const name = String(body.name || "").trim() || email.split("@")[0];
        if (!email || !email.includes("@")) return sendJson(res, 400, { ok: false, error: "Valid email required" });
        if (password.length < 6) return sendJson(res, 400, { ok: false, error: "Password must be at least 6 characters" });
        const existing = await findUserByEmail(store, email);
        if (existing) return sendJson(res, 409, { ok: false, error: "Account already exists" });
        const user = await saveUser(store, {
          email, name,
          password_hash: hashPassword(password),
          role: "operator"
        });
        const token = createAuthToken(user.id);
        return sendJson(res, 201, { ok: true, token, user: { id: user.id, email: user.email, name: user.name, role: user.role } });
      }

      // ---------------- Auth: Login (public) ----------------
      if (method === "POST" && pathname === "/api/auth/login") {
        if (!authSecret()) {
          return sendJson(res, 503, { ok: false, error: "Account auth is not configured (set JARVIS_AUTH_SECRET, min 32 chars)." });
        }
        const body = await readBody(req);
        const email = String(body.email || "").trim().toLowerCase();
        const password = String(body.password || "");
        if (!email || !password) return sendJson(res, 400, { ok: false, error: "Email and password required" });
        const user = await findUserByEmail(store, email);
        if (!user || !verifyPassword(password, user.password_hash)) {
          return sendJson(res, 401, { ok: false, error: "Invalid email or password" });
        }
        await patchUser(store, user.id, { last_login: new Date().toISOString() });
        const token = createAuthToken(user.id);
        return sendJson(res, 200, { ok: true, token, user: { id: user.id, email: user.email, name: user.name, role: user.role } });
      }

      // ---------------- Auth: Get current user (requires token) ----------------
      if (method === "GET" && pathname === "/api/auth/me") {
        const authHeader2 = req.headers.authorization || "";
        const userToken = authHeader2.startsWith("Bearer ") ? authHeader2.slice(7) : null;
        const userId = verifyAuthToken(userToken);
        if (!userId) return sendJson(res, 401, { ok: false, error: "Invalid or expired token" });
        const user = await findUserById(store, userId);
        if (!user) return sendJson(res, 404, { ok: false, error: "User not found" });
        return sendJson(res, 200, { ok: true, user: { id: user.id, email: user.email, name: user.name, role: user.role } });
      }

      const authHeader = req.headers.authorization || "";
      const bearerToken = authHeader.startsWith("Bearer ") ? authHeader.slice(7) : null;
      const operator = !!process.env.JARVIS_OPERATOR_TOKEN && safeEqualString(bearerToken, process.env.JARVIS_OPERATOR_TOKEN);
      const authUserId = operator ? null : verifyAuthToken(bearerToken);
      const authenticated = operator || !!authUserId;
      const cron = pathname === "/api/cron/tick" && !!process.env.CRON_SECRET && safeEqualString(bearerToken, process.env.CRON_SECRET);
      const identity = deviceIdentity(req);
      const denied = () => sendJson(res, 401, {ok:false, error:"Authorization required"});
      // Device routes get a short, secret-free reason code so "Pair now" can tell the
      // user whether the JSON map, the token, or the Device ID needs attention.
      const deviceDenied = () => sendJson(res, 401, {
        ok: false,
        error: "Authorization required",
        code: deviceAuthFailureCode(req)
      });
      const identityAllowed = ["/api/notifications", "/api/command", "/api/agent", "/api/agent/computer-use", "/api/agent/ui-step", "/api/agent/mail/summarize", "/api/agent/mail/draft", "/api/agent/ask-context", "/api/agent/run", "/api/agent/harness/status", "/api/agent/runs",
"/api/founder/brief", "/api/founder/board", "/api/founder/capture", "/api/agent/youtube", "/api/agent/inspect", "/api/agent/browser", "/api/chat", "/api/chat/session", "/api/perception/describe", "/api/abilities", "/api/capabilities/expansion", "/api/memory", "/api/briefing", "/api/agent/automations", "/api/sandbox/status", "/api/sandbox/terminal", "/api/code/status", "/api/code/search", "/api/code/outline", "/api/code/dependencies", "/api/models/status", "/api/spending/status", "/api/obscura/status", "/api/roi", "/api/roi/digest", "/api/roi/outcome", "/api/arena/usage", "/api/routines", "/api/routines/replay", "/api/github/status", "/api/github/prs", "/api/deck", "/api/deck/data", "/api/utility/run", "/api/utility/weather", "/api/utility/news", "/api/utility/translate", "/api/utility/math", "/api/utility/define", "/api/utility/convert", "/api/utility/fun", "/api/utility/stocks", "/api/utility/wikipedia", "/api/utility/rss", "/api/utility/transcript"];
      const identityCommandAction = /^\/api\/commands\/[^/]+\/(approve|cancel)$/.test(pathname);
      const identityAutomationAction = /^\/api\/agent\/automations\/[^/]+(?:\/toggle)?$/.test(pathname);
      const identityRunAction = /^\/api\/agent\/runs\/[^/]+(?:\/(step|pause))?$/.test(pathname);
      const identityFounderAction = /^\/api\/founder\/capture\/[^/]+\/done$/.test(pathname);
      const identityRouteAllowed = identityAllowed.includes(pathname) || identityCommandAction || identityAutomationAction || identityRunAction || identityFounderAction;
      if (deviceRoutes.has(pathname) ? !identity : !authenticated && !cron && !(identity && identityRouteAllowed)) {
        return deviceRoutes.has(pathname) ? deviceDenied() : denied();
      }

      // Local spending telemetry is safe for an authenticated phone/user, but
      // only the operator token can stop or explicitly resume remote requests.
      if (method === "GET" && pathname === "/api/spending/status") {
        try {
          return sendJson(res, 200, { ok: true, spending: await getSpendingGuard().status() });
        } catch (error) {
          return sendModelError(res, error, 503);
        }
      }
      if (method === "GET" && pathname === "/api/obscura/status") {
        const { obscuraStatus } = await load("../src/skills/obscura.mjs");
        return sendJson(res, 200, obscuraStatus());
      }
      // ---------------- Tier 1: Outcome/ROI ledger, Arena usage & 0-token routines ----------------
      if (pathname === "/api/roi" || pathname === "/api/roi/digest" || pathname === "/api/arena/usage" ||
          pathname === "/api/routines" || pathname === "/api/routines/replay" || pathname === "/api/roi/outcome") {
        const { roiSummary, replayWinRoutine, normalizeOutcome, balanceGuard } =
          await load("../src/harness/roi.mjs");
        if (method === "GET" && pathname === "/api/routines") {
          const settings = await store.getSettings();
          return sendJson(res, 200, {
            ok: true,
            routines: (settings.winRoutines || []).map((r) => ({
              id: r.id, name: r.name, outcome: r.outcome, steps: r.steps.length,
              savedUsdEstimate: r.savedUsdEstimate, uses: r.uses, createdAt: r.createdAt
            }))
          });
        }
        if (method === "POST" && pathname === "/api/routines/replay") {
          const body = await readBody(req, 8192);
          const settings = await store.getSettings();
          const replay = replayWinRoutine(settings.winRoutines || [], String(body?.goal || ""));
          if (!replay) return sendJson(res, 200, { ok: true, replayed: false, tokensUsed: 0 });
          const updated = (settings.winRoutines || []).map((r) =>
            r.id === replay.routineId ? { ...r, uses: Number(r.uses || 0) + 1 } : r);
          await store.updateSettings({ winRoutines: updated });
          return sendJson(res, 200, replay);
        }
        if (method === "POST" && pathname === "/api/roi/outcome") {
          const body = await readBody(req, 8192);
          const id = String(body?.id || "").trim();
          const settings = await store.getSettings();
          const rows = settings.roiRows || [];
          const idx = rows.findIndex((r) => r.id === id);
          if (idx < 0) return sendJson(res, 404, { ok: false, error: "ROI row not found", code: "ROI_NOT_FOUND" });
          const patched = { ...rows[idx], outcome: normalizeOutcome(body.outcome) };
          if (body.earnedUsd !== undefined) patched.earnedUsd = Number(body.earnedUsd) || 0;
          if (body.savedUsd !== undefined) patched.savedUsd = Number(body.savedUsd) || 0;
          if (body.leads !== undefined) patched.leads = Math.max(0, Math.floor(Number(body.leads) || 0));
          rows[idx] = patched;
          await store.updateSettings({ roiRows: rows });
          return sendJson(res, 200, { ok: true, row: patched });
        }
        if (method === "GET") {
          const summary = await roiSummary(store, { env: process.env });
          if (pathname === "/api/arena/usage") {
            const settings = await store.getSettings();
            const guard = balanceGuard(process.env, settings.arenaUsage || {});
            return sendJson(res, 200, {
              ok: true,
              usage: settings.arenaUsage || {},
              guard,
              cacheReadTokens: Number(settings.arenaUsage?.cacheReadTokens || 0),
              cachedCalls: Number(settings.arenaUsage?.cachedCalls || 0),
              digest: `Arena aaj: $${summary.today.spendUsd.toFixed(4)} kharch, ${summary.today.tasks} kaam, ` +
                `${summary.today.leads} leads, $${summary.today.earnedUsd.toFixed(2)} attributed. ` +
                `Prompt cache: ${Number(settings.arenaUsage?.cacheReadTokens || 0)} tokens read. ` +
                `${guard.low || guard.exhausted ? guard.warning : "Balance theek hai (estimated)."}`
            });
          }
          if (pathname === "/api/roi/digest") {
            const t = summary.today;
            return sendJson(res, 200, {
              ok: true,
              card: `Aaj kharch $${t.spendUsd.toFixed(4)} (₹${(t.spendUsd * 84).toFixed(1)}) → ${t.verified}/${t.tasks} kaam done, ${t.leads} leads, $${t.earnedUsd.toFixed(2)} attributed (₹${(t.earnedUsd * 84).toFixed(0)}).`,
              summary,
              lowBalanceAlert: summary.arena.low || summary.arena.exhausted ? summary.arena.warning : null
            });
          }
          return sendJson(res, 200, summary);
        }
        return sendJson(res, 405, { ok: false, error: "Method not allowed", code: "METHOD_NOT_ALLOWED" });
      }
      if (method === "POST" && pathname === "/api/spending/emergency-stop") {
        if (!operator) return denied();
        try {
          const body = await readBody(req, 4096);
          if (typeof body.stop !== "boolean") {
            return sendJson(res, 400, { ok: false, error: "stop must be true or false", code: "INVALID_SPENDING_STOP" });
          }
          if (!body.stop && body.confirm !== "RESUME_REMOTE_SPENDING") {
            return sendJson(res, 400, {
              ok: false,
              error: "Resume requires confirm=RESUME_REMOTE_SPENDING",
              code: "SPENDING_RESUME_CONFIRMATION_REQUIRED"
            });
          }
          const spending = await getSpendingGuard().setEmergencyStop(
            body.stop,
            String(body.reason || "").slice(0, 300)
          );
          return sendJson(res, 200, { ok: true, spending });
        } catch (error) {
          return sendModelError(res, error, 503);
        }
      }

      // External, ephemeral terminal. Device tokens are scoped to their own identity;
      // account tokens use the account as the rate-limit owner. Operator/cron tokens
      // are deliberately not accepted for interactive command execution.
      if (pathname === "/api/sandbox/status" || pathname === "/api/sandbox/terminal") {
        if (!identity && !authUserId) return denied();
        if (method === "GET" && pathname === "/api/sandbox/status") {
          return sendJson(res, 200, sandboxProviderStatus(sandboxEnv));
        }
        if (method === "POST" && pathname === "/api/sandbox/terminal") {
          try {
            const body = await readBody(req, 100_000);
            if (body.deviceId !== undefined && (!identity || body.deviceId !== identity)) return denied();
            const receipt = await runEphemeralTerminal({
              body,
              owner: identity ? `device:${identity}` : `user:${authUserId}`,
              env: sandboxEnv,
              loadRuntime: sandboxRuntimeFactory ? () => sandboxRuntimeFactory(sandboxEnv) : null,
              now: sandboxNow()
            });
            return sendJson(res, 200, receipt);
          } catch (error) {
            const status = Number.isInteger(error?.status) && error.status >= 400 && error.status < 600
              ? error.status
              : 500;
            const safeMessage = status < 500 || error?.code === "SANDBOX_SETUP_REQUIRED";
            return sendJson(res, status, {
              ok: false,
              error: safeMessage ? error.message : "Sandbox request could not be completed.",
              code: error?.code || "SANDBOX_ERROR"
            });
          }
        }
      }

      // Bounded repository reading is separately opt-in. The owner and root
      // are server-derived; request bodies can never select another owner/root.
      if (["/api/code/status", "/api/code/search", "/api/code/outline", "/api/code/dependencies"].includes(pathname)) {
        if (!identity && !authUserId) return denied();
        try {
          const code = await getCodeIntelligence();
          if (method === "GET" && pathname === "/api/code/status") {
            return sendJson(res, 200, await code.status());
          }
          if (method !== "POST" || pathname === "/api/code/status") {
            return sendJson(res, 405, { ok: false, error: "Method not allowed", code: "METHOD_NOT_ALLOWED" });
          }
          const body = await readBody(req, 32_000);
          if (!body || typeof body !== "object" || Array.isArray(body)) {
            return sendJson(res, 400, { ok: false, error: "A JSON object is required", code: "INVALID_CODE_REQUEST" });
          }
          if (body.deviceId !== undefined && (!identity || body.deviceId !== identity)) return denied();
          if (body.owner !== undefined || body.root !== undefined || body.repositoryRoot !== undefined) {
            return sendJson(res, 400, { ok: false, error: "Owner and repository root are server-controlled", code: "SERVER_CONTROLLED_CODE_SCOPE" });
          }
          const owner = identity ? `device:${identity}` : `user:${authUserId}`;
          const common = { owner, confirmation: body.confirm };
          let result;
          if (pathname === "/api/code/search") {
            result = await code.search({ ...common, query: body.query, path: body.path ?? "", limit: body.limit ?? 50 });
          } else if (pathname === "/api/code/outline") {
            result = await code.outline({ ...common, path: body.path });
          } else {
            result = await code.dependencies({ ...common, path: body.path });
          }
          return sendJson(res, 200, result);
        } catch (error) {
          const status = Number.isInteger(error?.status) && error.status >= 400 && error.status < 600 ? error.status : 500;
          const safeMessage = status < 500 || error?.code === "CODE_INTELLIGENCE_SETUP_REQUIRED";
          return sendJson(res, status, {
            ok: false,
            error: safeMessage ? error.message : "Code intelligence request could not be completed.",
            code: error?.code || "CODE_INTELLIGENCE_ERROR"
          });
        }
      }

      // Voice-driven GitHub dev agent + lightweight cloud deck cards.
      // Token is server-side only; every write requires explicit phone Allow and
      // merges additionally require green CI check runs.
      if (pathname.startsWith("/api/github/") || pathname === "/api/deck" || pathname === "/api/deck/data") {
        if (!identity && !authUserId) return denied();
        try {
          const agent = createGithubAgent({ env: githubEnv, fetchImpl: githubFetch });
          const deck = createCloudDeck({ env: githubEnv, store, githubAgent: agent });
          if (method === "GET" && pathname === "/api/github/status") return sendJson(res, 200, agent.status());
          if (method === "GET" && pathname === "/api/github/prs") {
            return sendJson(res, 200, await agent.listPullRequests({ limit: Number(urlObj.searchParams.get("limit")) || 8 }));
          }
          if (method === "GET" && pathname === "/api/deck") return sendJson(res, 200, deck.catalog());
          if (method === "GET" && pathname === "/api/deck/data") {
            return sendJson(res, 200, await deck.data(urlObj.searchParams.get("id"), { deviceId: identity || undefined }));
          }
          if (method !== "POST") return sendJson(res, 405, { ok: false, error: "Method not allowed", code: "METHOD_NOT_ALLOWED" });
          const body = await readBody(req, 250_000);
          if (!body || typeof body !== "object" || Array.isArray(body)) {
            return sendJson(res, 400, { ok: false, error: "A JSON object is required", code: "INVALID_GITHUB_REQUEST" });
          }
          if (body.deviceId !== undefined && (!identity || body.deviceId !== identity)) return denied();
          if (pathname === "/api/github/commit") return sendJson(res, 200, await agent.commit(body));
          if (pathname === "/api/github/pr") return sendJson(res, 200, await agent.createPr(body));
          if (pathname === "/api/github/merge") return sendJson(res, 200, await agent.merge(body));
          return sendJson(res, 404, { ok: false, error: "Unknown endpoint", code: "NOT_FOUND" });
        } catch (error) {
          const status = Number.isInteger(error?.status) && error.status >= 400 && error.status < 600 ? error.status : 502;
          const safeMessage = status < 500 || /SETUP|TOKEN|APPROVAL|CI_|MERGE|GITHUB_TOKEN/i.test(error?.code || "");
          return sendJson(res, status, {
            ok: false,
            error: safeMessage ? String(error?.message || "GitHub request failed").slice(0, 300) : "GitHub request could not be completed.",
            code: error?.code || "GITHUB_AGENT_ERROR"
          });
        }
      }

      // Expansion status is read-only and never accepts verification from a request.
      if (method === "GET" && pathname === "/api/capabilities/expansion") {
        const capabilities = getExpansionCapabilities({ env: capabilityEnv, verification: capabilityVerification });
        const errors = validateExpansionCatalog(capabilities);
        return sendJson(res, errors.length ? 500 : 200, {
          ok: errors.length === 0,
          capabilities,
          summary: expansionCapabilitySummary(capabilities),
          ...(errors.length ? { error: "Expansion capability catalog validation failed", details: errors } : {}),
          statusMeaning: {
            limited: "An implementation exists with explicit provider, device, or verification limits.",
            setup_required: "An adapter, external requirement, or configuration is still missing.",
            configured_unverified: "Configuration is present but no live proof has been recorded.",
            ready_verified: "Trusted server-side evidence and a proof reference are present."
          },
          verificationPolicy: "Environment variables and request parameters never constitute live proof."
        });
      }

      // Shared, honest capability matrix used by the dashboard and Android app.
      if (method === "GET" && pathname === "/api/abilities") {
        const catalogErrors = validateAbilityCatalog();
        if (catalogErrors.length) return sendJson(res, 500, { ok: false, error: "Ability catalog validation failed", details: catalogErrors });
        const category = urlObj.searchParams.get("category");
        const status = urlObj.searchParams.get("status");
        const query = urlObj.searchParams.get("q") || urlObj.searchParams.get("query") || "";
        const abilities = listAbilities({ category, status, query });
        return sendJson(res, 200, {
          ok: true,
          abilities,
          summary: abilitySummary(),
          filters: { category, status, query },
          statusMeaning: {
            ready: "Implementation exists; listed permissions and device support still apply.",
            limited: "Implementation exists with Android, provider, or verification limits.",
            api: "Available through a named Brain API skill, not necessarily as a voice command.",
            setup: "Connector, model, or device hook is not implemented yet."
          }
        });
      }
      const abilityMatch = pathname.match(/^\/api\/abilities\/([^/]+)$/);
      if (method === "GET" && abilityMatch) {
        const ability = getAbility(decodeURIComponent(abilityMatch[1]));
        return ability
          ? sendJson(res, 200, { ok: true, ability })
          : sendJson(res, 404, { ok: false, error: "Ability not found" });
      }

      // Full dashboard state
      if (method === "GET" && pathname === "/api/state") {

        const [settings, devices, commands, tasks, rules, notifications, vault, logs] =
          await Promise.all([
            store.getSettings(),
            store.listDevices(),
            store.listCommands(40),
            store.listTasks(),
            store.listRules(),
            store.listNotifications(30),
            store.listVault(30),
            store.listLogs(60)
          ]);

        const safeSettings = publicSettings(settings);
        return sendJson(res, 200, {
          ok: true,
          settings: safeSettings,
          automationCatalog: catalog,
          devices,
          commands,
          tasks,
          rules,
          notifications,
          vault,
          logs
        });
      }

      // Manual/Cron scheduler tick
      if ((method === "GET" || method === "POST") && pathname === "/api/cron/tick") {
        const fired = await tickScheduler(store);
        await purgeExpiredNotifications(store);
        return sendJson(res, 200, { ok: true, fired });
      }

      // Submit natural language command
      if (method === "POST" && pathname === "/api/command") {
        const body = await readBody(req);
        const prompt = String(body.prompt || "").trim();
        if (!prompt) {
          return sendJson(res, 400, { ok: false, error: "Command prompt is required" });
        }
        if (prompt.length > 4000) return sendJson(res, 400, { ok: false, error: "Keep commands under 4000 characters" });
        if (identity && body.deviceId !== identity) return denied();
        const result = await dispatchCommand(store, {
          prompt,
          deviceId: identity || body.deviceId || "auto",
          source: identity ? "device" : "user",
          operator: body.operator || null
        });
        return sendJson(res, 200, { ok: true, ...result });
      }

      // Approve sensitive command. A device token may act only on its own commands.
      const approveMatch = pathname.match(/^\/api\/commands\/([^/]+)\/approve$/);
      if (method === "POST" && approveMatch) {
        const commandId = decodeURIComponent(approveMatch[1]);
        if (identity) {
          const existing = await store.getCommand(commandId);
          if (!existing) return sendJson(res, 404, { ok: false, error: "Command not found" });
          if (existing.device_id !== identity) return sendJson(res, 403, { ok: false, error: "This device does not own the command" });
        }
        const updated = await approveCommand(store, commandId);
        if (!updated) return sendJson(res, 404, { ok: false, error: "Command not found" });
        return sendJson(res, 200, { ok: true, command: updated });
      }

      // Cancel command, with the same device-ownership boundary.
      const cancelMatch = pathname.match(/^\/api\/commands\/([^/]+)\/cancel$/);
      if (method === "POST" && cancelMatch) {
        const commandId = decodeURIComponent(cancelMatch[1]);
        if (identity) {
          const existing = await store.getCommand(commandId);
          if (!existing) return sendJson(res, 404, { ok: false, error: "Command not found" });
          if (existing.device_id !== identity) return sendJson(res, 403, { ok: false, error: "This device does not own the command" });
        }
        const updated = await cancelCommand(store, commandId);
        if (!updated) return sendJson(res, 404, { ok: false, error: "Command not found" });
        return sendJson(res, 200, { ok: true, command: updated });
      }

      // Toggle or delete scheduled task
      const taskToggleMatch = pathname.match(/^\/api\/tasks\/([^/]+)\/toggle$/);
      if (method === "POST" && taskToggleMatch) {
        const id = decodeURIComponent(taskToggleMatch[1]);
        const task = await store.getTask(id);
        if (!task) return sendJson(res, 404, { ok: false, error: "Task not found" });
        const updated = await store.updateTask(id, { enabled: !task.enabled });
        return sendJson(res, 200, { ok: true, task: updated });
      }

      const taskDeleteMatch = pathname.match(/^\/api\/tasks\/([^/]+)$/);
      if (method === "DELETE" && taskDeleteMatch) {
        await store.deleteTask(decodeURIComponent(taskDeleteMatch[1]));
        return sendJson(res, 200, { ok: true });
      }

      // Toggle or delete event rule
      const ruleToggleMatch = pathname.match(/^\/api\/rules\/([^/]+)\/toggle$/);
      if (method === "POST" && ruleToggleMatch) {
        const id = decodeURIComponent(ruleToggleMatch[1]);
        const rule = await store.getRule(id);
        if (!rule) return sendJson(res, 404, { ok: false, error: "Rule not found" });
        const updated = await store.updateRule(id, { enabled: !rule.enabled });
        return sendJson(res, 200, { ok: true, rule: updated });
      }

      const ruleDeleteMatch = pathname.match(/^\/api\/rules\/([^/]+)$/);
      if (method === "DELETE" && ruleDeleteMatch) {
        await store.deleteRule(decodeURIComponent(ruleDeleteMatch[1]));
        return sendJson(res, 200, { ok: true });
      }

      // Update Brain settings
      if (method === "POST" && pathname === "/api/settings") {
        const body = await readBody(req);
        const current = await store.getSettings();
        const patch = {};
        if (typeof body.confirm_sensitive_actions === "boolean") {
          patch.confirm_sensitive_actions = body.confirm_sensitive_actions;
        }
        if (typeof body.timezone === "string" && body.timezone.trim()) {
          patch.timezone = body.timezone.trim().slice(0, 80);
        }
        if (body.operator_profile && typeof body.operator_profile === "object" && !Array.isArray(body.operator_profile)) {
          patch.operator_profile = sanitizeOperatorProfile({
            ...(current.operator_profile || {}),
            ...body.operator_profile
          });
        }
        if (body.llm_config && typeof body.llm_config === "object") {
          const nextKey =
            body.llm_config.apiKey && body.llm_config.apiKey !== "••••••••"
              ? body.llm_config.apiKey
              : current.llm_config?.apiKey || "";
          patch.llm_config = {
            ...(current.llm_config || {}),
            ...body.llm_config,
            apiKey: nextKey
          };
        }
        const settings = await store.updateSettings(patch);
        await store.addLog("info", "settings", "Updated Brain settings.");
        return sendJson(res, 200, {
          ok: true,
          settings: publicSettings(settings)
        });
      }

      // Device telemetry update (for Simulator UI)
      const simTelMatch = pathname.match(/^\/api\/devices\/([^/]+)\/telemetry$/);
      if (method === "POST" && simTelMatch) {
        const deviceId = decodeURIComponent(simTelMatch[1]);
        const body = await readBody(req);
        let device = await store.getDevice(deviceId);
        if (!device && deviceId === "sim-pixel-9") {
          device = defaultSimulatorDevice();
        }
        if (!device) return sendJson(res, 404, { ok: false, error: "Device not found" });

        const nextTelemetry = {
          ...(device.telemetry || {}),
          ...body
        };
        const updated = await store.upsertDevice({
          ...device,
          online: true,
          last_seen_at: new Date().toISOString(),
          telemetry: nextTelemetry
        });
        const triggered = await evaluateRules(store, "telemetry", nextTelemetry, device.id, new Date(), device.telemetry);
        return sendJson(res, 200, { ok: true, device: updated, triggered });
      }

      // Real Android device registration (pairing token required)
      if (method === "POST" && pathname === "/api/devices/register") {
        const body = await readBody(req);
        const id = String(body.deviceId || body.id || makeId("android"));
        if (id !== identity) return deviceDenied();
        const device = await store.upsertDevice({
          id,
          name: String(body.name || body.model || "Android Phone"),
          model: String(body.model || "Android"),
          type: "android",
          online: true,
          last_seen_at: new Date().toISOString(),
          capabilities: body.capabilities || {},
          telemetry: body.telemetry || {},
          ...(body.operator ? { operator_profile: sanitizeOperatorProfile(body.operator) } : {})
        });
        await store.addLog("info", "bridge", `Device registered: ${device.name} (${device.id})`);
        return sendJson(res, 200, { ok: true, device });
      }

      // Real Android device heartbeat + poll pending commands (pairing token required)
      if (method === "POST" && pathname === "/api/devices/heartbeat") {
        const body = await readBody(req);

        const id = String(body.deviceId || body.id || "");
        if (!id) return sendJson(res, 400, { ok: false, error: "deviceId is required" });

        if (id !== identity) return denied();
        const existing = await store.getDevice(id);
        const telemetry = {
          ...(existing?.telemetry || {}),
          ...(body.telemetry || {})
        };
        const device = await store.upsertDevice({
          id,
          name: String(body.name || existing?.name || body.model || "Android Phone"),
          model: String(body.model || existing?.model || "Android"),
          type: "android",
          online: true,
          last_seen_at: new Date().toISOString(),
          capabilities: body.capabilities || existing?.capabilities || {},
          telemetry,
          ...(body.operator
            ? { operator_profile: sanitizeOperatorProfile(body.operator) }
            : existing?.operator_profile
              ? { operator_profile: sanitizeOperatorProfile(existing.operator_profile) }
              : {})
        });

        await evaluateRules(store, "telemetry", telemetry, device.id, new Date(), existing?.telemetry);
        const pending = await claimCommands(store, device.id);
        return sendJson(res, 200, { ok: true, device, commands: pending });
      }

      // Poll pending commands for Android device (pairing token required)
      if (method === "GET" && pathname === "/api/commands/poll") {
        const deviceId = urlObj.searchParams.get("deviceId") || "";
        if (!deviceId) {
          return sendJson(res, 400, { ok: false, error: "deviceId query param required" });
        }
        if (deviceId !== identity) return denied();
        const pending = await claimCommands(store, deviceId);
        return sendJson(res, 200, { ok: true, commands: pending });
      }

      // Acknowledge executed command from Android device (pairing token required)
      if (method === "POST" && pathname === "/api/commands/ack") {
        const body = await readBody(req);
        const commandId = String(body.commandId || "");
        if (!commandId) {
          return sendJson(res, 400, { ok: false, error: "commandId is required" });
        }
        const prior = await store.getCommand(commandId);
        if (!prior || prior.device_id !== identity) return denied();
        if (!["completed", "failed"].includes(body.status)) return sendJson(res, 400, {error:"Invalid result"});
        const resultMessage = String(body.resultMessage || "").trim();
        if (!resultMessage) return sendJson(res, 400, {error:"A factual Android result message is required"});
        const receiptActions = Array.isArray(body.actions) ? body.actions : [];
        const expectedActions = Array.isArray(prior.actions) ? prior.actions : [];
        const inconsistentCompletion = body.status === "completed" && (
          expectedActions.length === 0 ||
          receiptActions.length !== expectedActions.length ||
          receiptActions.some((action) => !["done", "completed"].includes(action?.status))
        );
        if (inconsistentCompletion) {
          return sendJson(res, 400, {error:"Completed acknowledgement conflicts with Android action receipts"});
        }
        if (prior.status === body.status) return sendJson(res, 200, {ok:true});
        const updated = await store.updateCommand(commandId, {
          status: body.status,
          result_message: resultMessage,
          ...(Array.isArray(body.actions) ? { actions: body.actions } : {})
        }, "executing");
        if (!updated) return sendJson(res, 409, {error:"Not executing"});
        await store.addLog(
          updated.status === "failed" ? "error" : "info",
          "android",
          `Command ${commandId} -> ${updated.status}: ${updated.result_message}`
        );
        return sendJson(res, 200, { ok: true, command: updated });
      }

      // Notification ingestion (from Simulator OR Android NotificationListenerService)
      if (method === "POST" && pathname === "/api/notifications") {
        const body = await readBody(req);
        const deviceId = String(body.deviceId || "sim-pixel-9");
        if (identity ? deviceId !== identity : deviceId !== "sim-pixel-9") return denied();
        const incoming = {
          device_id: deviceId,
          app: String(body.app || "System"),
          sender: String(body.sender || "Notification"),
          text: String(body.text || "")
        };
        await purgeExpiredNotifications(store);
        const skipped = isNoiseNotification({ ...incoming, packageName: body.packageName })
          ? "noise"
          : (await store.hasRecentNotification(incoming, new Date(Date.now() - DUPLICATE_WINDOW_MS).toISOString()))
            ? "duplicate"
            : null;
        if (skipped) return sendJson(res, 200, { ok: true, skipped, triggered: [] });
        // The message text lives only in the notifications table, so the
        // retention window covers every copy.
        const notif = await store.createNotification({ id: makeId("notif"), ...incoming, read: false });
        const triggered = await evaluateRules(store, "notification", notif, deviceId);
        return sendJson(res, 200, { ok: true, notification: notif, triggered });
      }

      // ---------------- Marcus X: agent ----------------
      if (method === "POST" && pathname === "/api/agent") {
        const body = await readBody(req, 100_000);
        const prompt = String(body.prompt || "").trim();
        if (!prompt) return sendJson(res, 400, { ok: false, error: "prompt is required" });
        const deviceId = identity || body.deviceId || "auto";
        try {
          // Deterministic plan hamesha backup ban ke rehta hai — model na ho to bhi kaam chalta hai.
          let deterministic = null;
          try {
            const settings = await store.getSettings();
            deterministic =
              (await assistantPlan(store, settings, prompt, identity ? "device" : "user")) ||
              (await planCommand(prompt, settings.llm_config));
          } catch {
            deterministic = null;
          }
          const result = await dispatchAgentCommand(store, {
            prompt,
            deviceId,
            source: identity ? "device" : "user",
            sessionId: body.sessionId || null,
            deterministic
          });
          return sendJson(res, 200, { ok: true, ...result });
        } catch (err) {
          return sendJson(res, err.status === 400 ? 400 : 503, { ok: false, error: err.message });
        }
      }

      // ---------------- Marcus X: session chat (multi-turn + memory) ----------------
      if (method === "POST" && pathname === "/api/chat/session") {
        const body = await readBody(req, 100_000);
        if (identity && body.deviceId && body.deviceId !== identity) return denied();
        // Timing breadcrumbs: a message that never shows up here never reached
        // the Brain, which is the difference between a phone-side timeout and a
        // slow model. Message text itself is never logged.
        const chatStartedAt = Date.now();
        const chatMeta = { device: identity || body.deviceId || "auto", chars: String(body.message || "").length };
        const traceChat = (level, message, meta) =>
          store.addLog(level, "chat", message, meta).catch(() => null);
        await traceChat("info", "chat:start", chatMeta);
        if (identity && body.sessionId) {
          const ownedSession = await store.getSession(String(body.sessionId));
          if (!ownedSession || ownedSession.device_id !== identity) {
            return sendJson(res, 403, { ok: false, error: "This chat session does not belong to this phone" });
          }
        }
        try {
          const result = await routeAndExecute(store, {
            sessionId: body.sessionId || null,
            message: body.message,
            deviceId: identity || body.deviceId || "auto",
            device: identity ? { id: identity } : null,
            operator: body.operator || null,
            source: identity ? "device" : "user"
          });
          const ms = Date.now() - chatStartedAt;
          await traceChat(ms > 10_000 ? "warn" : "info", "chat:done", {
            ...chatMeta,
            ms,
            modelUsed: result.modelUsed === true,
            ...(result.modelErrorCode ? { code: result.modelErrorCode } : {})
          });
          return sendJson(res, 200, { ok: true, ...result });
        } catch (error) {
          const ms = Date.now() - chatStartedAt;
          await traceChat("error", "chat:failed", {
            ...chatMeta,
            ms,
            code: error?.code || null,
            error: String(error?.message || error).slice(0, 200)
          });
          const hint = failureHint(error);
          return sendJson(res, 503, {
            ok: false,
            code: error?.code || hint?.code || "CHAT_FAILED",
            ...(hint ? { reason: hint.reason, fix: hint.fix } : {}),
            error: "Brain could not finish this message. Nothing is assumed to have run.",
            ms
          });
        }
      }

      // ---------------- Marcus X: memory ----------------
      if (method === "GET" && pathname === "/api/memory") {
        const [memories, summary] = await Promise.all([
          store.listMemories(100, identity),
          memorySummary(store, identity)
        ]);
        return sendJson(res, 200, { ok: true, memories, summary });
      }
      if (method === "POST" && pathname === "/api/memory") {
        const body = await readBody(req);
        const text = String(body.text || "").trim();
        if (!text) return sendJson(res, 400, { ok: false, error: "text is required" });
        if (text.length > 2000) return sendJson(res, 400, { ok: false, error: "Keep memories under 2000 characters" });
        const explicit = body.explicit === true;
        const result = await remember(store, {
          text,
          source: "user",
          deviceId: identity,
          explicit,
          allowModel: !explicit
        });
        return sendJson(res, 200, { ok: true, ...result });
      }
      if (method === "DELETE" && pathname === "/api/memory") {
        const body = await readBody(req);
        const id = body.id || urlObj.searchParams.get("id") || null;
        const query = body.query || urlObj.searchParams.get("q") || urlObj.searchParams.get("query") || null;
        const all = body.all === true || urlObj.searchParams.get("all") === "true";
        // A phone may delete only one of its own memories after explicit UI
        // confirmation. Broad/all deletes remain operator-only.
        if (identity && (!id || query || all)) {
          return sendJson(res, 400, { ok: false, error: "Device deletes require one explicit memory id" });
        }
        const result = await forget(store, { id, query, all, deviceId: identity });
        if (identity && result.deleted === 0) {
          return sendJson(res, 404, { ok: false, error: "Memory not found", deleted: 0, ids: [] });
        }
        return sendJson(res, 200, { ok: true, ...result });
      }

      // ---------------- Marcus X: models / budget / traces ----------------
      // Device-safe model routes only. Never serialize provider configuration or API keys here.
      if (method === "GET" && pathname === "/api/models/status") {
        const cfg = llmConfig();
        // Whitelist route fields: model overrides must never become a credential leak.
        // "configured" means a provider credential exists; it is not a reachability probe.
        const models = Object.fromEntries(Object.entries(cfg.models || {}).map(([tier, value]) => {
          const route = value && typeof value === "object" ? value : {};
          const provider = typeof route.provider === "string" ? route.provider : "";
          const model = typeof value === "string"
            ? value
            : typeof route.model === "string" ? route.model : "";
          return [tier, {
            provider: provider || null,
            model: model || null,
            configured: Boolean(provider && model && cfg.providers?.[provider]?.apiKey)
          }];
        }));
        let spending;
        try { spending = await getSpendingGuard().status(); } catch (error) {
          return sendModelError(res, error, 503);
        }
        return sendJson(res, 200, {
          ok: true,
          config: { enabled: cfg.enabled === true, models, explicitModelsOnly: true, automaticFallback: false },
          spending
        });
      }
      if (method === "GET" && pathname === "/api/models") {
        const cfg = llmConfig();
        const budget = await budgetStatus(store, cfg, new Date());
        let spending;
        try { spending = await getSpendingGuard().status(); } catch (error) {
          return sendModelError(res, error, 503);
        }
        return sendJson(res, 200, { ok: true, config: maskedConfig(cfg), budget, spending });
      }
      if (method === "GET" && pathname === "/api/traces") {
        const traces = await store.listTraces(50);
        return sendJson(res, 200, { ok: true, traces });
      }

      // ---------------- Marcus X: goals / proactive ----------------
      if (method === "GET" && pathname === "/api/goals") {
        return sendJson(res, 200, { ok: true, goals: await store.listGoals() });
      }
      if (method === "POST" && pathname === "/api/goals") {
        const body = await readBody(req);
        const goal = await createGoal(store, {
          title: body.title,
          deviceId: body.deviceId || "auto",
          useModel: body.useModel !== false
        });
        return sendJson(res, 200, { ok: true, goal });
      }
      const goalDeleteMatch = pathname.match(/^\/api\/goals\/([^/]+)$/);
      if (method === "DELETE" && goalDeleteMatch) {
        await store.deleteGoal(decodeURIComponent(goalDeleteMatch[1]));
        return sendJson(res, 200, { ok: true });
      }
      if ((method === "GET" || method === "POST") && pathname === "/api/proactive/tick") {
        const result = await tickProactive(store, new Date());
        return sendJson(res, 200, { ok: true, ...result });
      }
      // Phone-scoped automation management. Creation is deterministic and safe-action
      // validated; it never exposes the broad operator command path as an enrollment API.
      if (pathname === "/api/agent/automations") {
        if (!identity) return denied();
        try {
          if (method === "GET") {
            const result = await listDeviceAutomations(store, identity);
            return sendJson(res, 200, { ok: true, ...result });
          }
          if (method === "POST") {
            const body = await readBody(req);
            const result = await createDeviceAutomation(store, {
              prompt: body.prompt,
              deviceId: identity
            });
            return sendJson(res, 200, { ok: true, ...result });
          }
          return sendJson(res, 405, { ok: false, error: "Method not allowed" });
        } catch (err) {
          const status = Number.isInteger(err.status) ? err.status : 500;
          return sendJson(res, status, { ok: false, error: status === 500 ? "Automation request could not be completed" : err.message });
        }
      }
      const automationMatch = pathname.match(/^\/api\/agent\/automations\/([^/]+)(\/toggle)?$/);
      if (automationMatch) {
        if (!identity) return denied();
        const id = decodeURIComponent(automationMatch[1]);
        const kind = urlObj.searchParams.get("kind") || "task";
        if (kind !== "task" && kind !== "rule") return sendJson(res, 400, { ok: false, error: "kind must be task or rule" });
        try {
          if (method === "DELETE" && !automationMatch[2]) {
            const result = await deleteDeviceAutomation(store, { deviceId: identity, id, kind });
            return sendJson(res, 200, result);
          }
          if (method === "POST" && automationMatch[2] === "/toggle") {
            const body = await readBody(req);
            const result = await setDeviceAutomationEnabled(store, {
              deviceId: identity,
              id,
              kind,
              enabled: body.enabled
            });
            return sendJson(res, 200, { ok: true, ...result });
          }
          return sendJson(res, 405, { ok: false, error: "Method not allowed" });
        } catch (err) {
          const status = Number.isInteger(err.status) ? err.status : 500;
          return sendJson(res, status, { ok: false, error: status === 500 ? "Automation change could not be confirmed" : err.message });
        }
      }

      if (method === "GET" && pathname === "/api/briefing") {
        try {
          const requested = urlObj.searchParams.get("deviceId");
          if (identity && requested && requested !== identity) return denied();
          const device = identity
            ? await store.getDevice(identity)
            : await resolveTargetDevice(store, requested || "auto");
          if (!device || (identity && device.id !== identity)) {
            return sendJson(res, 403, { ok: false, error: "Register this phone with Pair now first" });
          }
          const settings = await store.getSettings();
          const result = await dailyBriefing2(store, device, settings, {
            useModel: urlObj.searchParams.get("model") !== "0"
          });
          let activity = [];
          let activityError = false;
          try {
            const rows = await store.listCommands(12, device.id);
            activity = rows
              .filter((command) => command.device_id === device.id)
              .slice(0, 8)
              .map((command) => ({
                id: String(command.id || ""),
                title: String(command.summary || command.prompt || "Marcus request").slice(0, 160),
                status: String(command.status || "not reported").slice(0, 40),
                detail: String(command.result_message || "").slice(0, 300),
                source: String(command.source || "chat").slice(0, 40),
                createdAt: String(command.created_at || "")
              }));
          } catch {
            activityError = true;
          }
          return sendJson(res, 200, { ok: true, ...result, activity, activityError, device: device.id });
        } catch (err) {
          return sendJson(res, 503, { ok: false, error: "Briefing is temporarily unavailable" });
        }
      }

      // ---------------- Marcus X: skills ----------------
      if (method === "GET" && pathname === "/api/skills") {
        const installed = await store.listSkills();
        return sendJson(res, 200, { ok: true, skills: listSkillManifests(), installed });
      }
      if (method === "POST" && pathname === "/api/skills") {
        const body = await readBody(req);
        const skill = await registerSkill(store, body);
        return sendJson(res, 200, { ok: true, skill });
      }
      if (method === "POST" && pathname === "/api/skills/run") {
        const body = await readBody(req);
        const result = await executeSkill(store, { skill: body.skill, arguments: body.arguments || {} });
        return sendJson(res, 200, { ok: true, ...result });
      }

      // ---------------- UI step agent (screen + web) and mail helpers ----------------
      // ---------------- Marcus Harness: full tool-calling agent ----------------
      if (method === "GET" && pathname === "/api/agent/harness/status") {
        const { harnessStatus, harnessConfig } = await import("../src/harness/index.mjs");
        const providers = harnessStatus();
        const { harnessReadiness } = await import("../src/harness/readiness.mjs");
        return sendJson(res, 200, { ok: true, configured: providers.length > 0, providers, config: harnessConfig(), readiness: harnessReadiness() });
      }
      if (pathname === "/api/agent/runs" || /^\/api\/agent\/runs\/[^/]+(?:\/(step|pause))?$/.test(pathname)) {
        const { createAgentRun, advanceAgentRun, pauseAgentRun } = await import("../src/harness/runs.mjs");
        const parts = pathname.split("/").filter(Boolean); // api, agent, runs, id?, action?
        const runId = parts[3] ? decodeURIComponent(parts[3]) : null;
        const action = parts[4] || null;
        try {
          if (method === "GET" && !runId) {
            const runs = await store.listAgentRuns(30, identity || null);
            return sendJson(res, 200, { ok: true, runs });
          }
          if (method === "GET" && runId && !action) {
            const run = await store.getAgentRun(runId);
            return run ? sendJson(res, 200, { ok: true, run }) : sendJson(res, 404, { ok: false, error: "Run not found" });
          }
          if (method === "POST" && !runId) {
            const body = await readBody(req, 200_000);
            const run = await createAgentRun(store, {
              title: body.title, goal: body.goal, deviceId: identity || body.deviceId || "auto",
              phone: body.phone, language: body.language
            });
            return sendJson(res, 201, { ok: true, run });
          }
          if (method === "POST" && runId && action === "step") {
            const body = await readBody(req, 600_000);
            const out = await advanceAgentRun(store, {
              id: runId, toolResults: body.toolResults, goal: body.goal,
              phone: body.phone, language: body.language || "Hinglish"
            });
            if (!out) return sendJson(res, 404, { ok: false, error: "Run not found" });
            return sendJson(res, 200, { ok: true, ...out });
          }
          if (method === "POST" && runId && action === "pause") {
            const run = await pauseAgentRun(store, runId);
            return run ? sendJson(res, 200, { ok: true, run }) : sendJson(res, 404, { ok: false, error: "Run not found" });
          }
          return sendJson(res, 405, { ok: false, error: "Method not allowed" });
        } catch (err) {
          if (err.code === "HARNESS_NOT_CONFIGURED") {
            return sendJson(res, 503, { ok: false, code: "HARNESS_NOT_CONFIGURED", error: "No agent model configured on the Brain." });
          }
          const { spendingHint } = await import("../src/harness/spending-hints.mjs");
          const hint = spendingHint(err);
          if (hint) return sendJson(res, hint.status, { ok: false, code: err.code, error: hint.message, retryAt: err.resetAt || undefined });
          return sendJson(res, err.status && err.status < 500 ? 400 : 503, { ok: false, code: err.code || "RUN_ERROR", error: String(err.message || err).slice(0, 400) });
        }
      }
      if (method === "POST" && pathname === "/api/agent/run") {
        const { runHarness } = await import("../src/harness/index.mjs");
        const body = await readBody(req, 600_000);
        try {
          const result = await runHarness({
            goal: body.goal,
            transcript: body.transcript,
            state: body.state,
            toolResults: body.toolResults,
            phone: body.phone,
            language: body.language,
            store,
            deviceId: identity || body.deviceId || "auto"
          });
          return sendJson(res, 200, { ok: true, ...result });
        } catch (err) {
          if (err.code === "HARNESS_NOT_CONFIGURED") {
            return sendJson(res, 503, { ok: false, code: "HARNESS_NOT_CONFIGURED", error: "My lord, Brain par koi AI model set nahi hai. Vercel me ARENA_API_KEY (ya ANTHROPIC/OPENAI key + model) daal kar redeploy kijiye." });
          }
          const { spendingHint } = await import("../src/harness/spending-hints.mjs");
          const hint = spendingHint(err);
          if (hint) {
            return sendJson(res, hint.status, { ok: false, code: err.code, error: hint.message, retryAt: err.resetAt || undefined });
          }
          return sendJson(res, err.status && err.status < 500 ? 400 : 503, { ok: false, code: err.code || "HARNESS_ERROR", error: String(err.message || err).slice(0, 400) });
        }
      }

      // ---------------- Solo founder / developer command center ----------------
      if (pathname.startsWith("/api/founder/")) {
        const { addCapture, completeCapture, founderBoard, founderBrief } = await import("../src/founder/board.mjs");
        const deviceId = identity || "auto";
        try {
          if (method === "GET" && (pathname === "/api/founder/brief" || pathname === "/api/founder/board")) {
            const mode = String(new URL(req.url, "http://localhost").searchParams.get("mode") || "today");
            return sendJson(res, 200, {
              ok: true,
              ...(pathname === "/api/founder/brief"
                ? await founderBrief(store, { deviceId, mode: mode === "wrap" ? "wrap" : "today" })
                : await founderBoard(store, { deviceId }))
            });
          }
          if (method === "POST" && pathname === "/api/founder/capture") {
            const body = await readBody(req, 50_000);
            const item = await addCapture(store, { text: body.text, type: body.type, deviceId });
            return sendJson(res, 201, { ok: true, item });
          }
          const doneMatch = pathname.match(/^\/api\/founder\/capture\/([^/]+)\/done$/);
          if (method === "POST" && doneMatch) {
            const item = await completeCapture(store, { id: decodeURIComponent(doneMatch[1]), deviceId });
            return item ? sendJson(res, 200, { ok: true, item }) : sendJson(res, 404, { ok: false, error: "Open capture not found" });
          }
          return sendJson(res, 405, { ok: false, error: "Method not allowed" });
        } catch (err) {
          return sendJson(res, err.status && err.status < 500 ? 400 : 503, { ok: false, error: String(err.message || err).slice(0, 300) });
        }
      }

      if (method === "POST" && (pathname === "/api/agent/ui-step" || pathname === "/api/agent/mail/summarize" || pathname === "/api/agent/mail/draft" || pathname === "/api/agent/ask-context")) {
        const { planUiStep, summarizeMail, draftMail, answerWithContext } = await import("../src/agent/ui-agent.mjs");
        const body = await readBody(req, 200_000);
        try {
          if (pathname === "/api/agent/ui-step") {
            const step = await planUiStep({
              goal: body.goal,
              mode: body.mode,
              snapshot: body.snapshot,
              history: body.history,
              app: body.app,
              store,
              sessionId: identity
            });
            return sendJson(res, 200, { ok: true, step });
          }
          if (pathname === "/api/agent/mail/summarize") {
            const summary = await summarizeMail({ emails: body.emails, question: body.question, store, sessionId: identity });
            return sendJson(res, 200, { ok: true, summary });
          }
          if (pathname === "/api/agent/ask-context") {
            const answer = await answerWithContext({ question: body.question, context: body.context, kind: body.kind, store, sessionId: identity });
            return sendJson(res, 200, { ok: true, answer });
          }
          const draft = await draftMail({ instruction: body.instruction, store, sessionId: identity });
          return sendJson(res, 200, { ok: true, draft });
        } catch (err) {
          return sendJson(res, err.status === 400 ? 400 : 503, { ok: false, error: err.message });
        }
      }

      // ---------------- Marcus X: perception ----------------
      if (method === "POST" && pathname === "/api/perception/describe") {
        // Base64 images are bounded before decoding/model accounting.
        const body = await readBody(req, 2_000_000);
        try {
          const state = await describeScreen({
            imageBase64: body.imageBase64 || null,
            imageUrl: body.imageUrl || null,
            prompt: body.prompt || "Describe this screen.",
            store,
            sessionId: identity
          });
          const summary = await summarizeScreen(state, { store, sessionId: identity });
          return sendJson(res, 200, { ok: true, state, summary });
        } catch (err) {
          return sendJson(res, err.status === 400 ? 400 : 503, { ok: false, error: err.message });
        }
      }

      if (pathname.startsWith("/api/utility/")) {
      // ---------------- All Skills (Utility, Phone, Web, AI, Productivity) ----------------
      const { utilitySkills, getWeather, getNews, translate, convertUnit, defineWord, solveMath, findSynonyms, getIPInfo, getJoke, getFact, convertCurrency, getStockPrice, getWikipediaSummary, readRssFeed, getYoutubeTranscript } = await load("../src/skills/utility-skills.mjs");
      const { phoneSkills, screenOCR, createSmartReminder, analyzeAppUsage, getBatteryTips, getFocusModeConfig, organizeFiles } = await load("../src/skills/phone-skills.mjs");
      const { webSkills, webSearch, readWebPage, summarizeText, shortenUrl, lookupIP, checkPasswordStrength, analyzeText, generatePalette } = await load("../src/skills/web-skills.mjs");
      const { aiSkills, analyzeSentiment, getTTSConfig, generateName, romanNumeral, calculateAge, findEmoji, generateLorem, calculateHours } = await load("../src/skills/ai-skills.mjs");
      const { productivitySkills, createEmailDraft, planDay, trackHealth, planWorkout, planStudy, findRecipe, generateInvoice, planTrip } = await load("../src/skills/productivity-skills.mjs");

      if (method === "GET" && pathname === "/api/utility/skills") {
        const allSkills = [
          ...utilitySkills.map(s => ({ ...s, type: "utility" })),
          ...phoneSkills.map(s => ({ ...s, type: "phone" })),
          ...webSkills.map(s => ({ ...s, type: "web" })),
          ...aiSkills.map(s => ({ ...s, type: "ai" })),
          ...productivitySkills.map(s => ({ ...s, type: "productivity" }))
        ];
        return sendJson(res, 200, {
          ok: true,
          utility: utilitySkills.map(s => ({ name: s.name, description: s.description, category: s.category })),
          phone: phoneSkills.map(s => ({ name: s.name, description: s.description, category: s.category, sensitive: s.sensitive })),
          web: webSkills.map(s => ({ name: s.name, description: s.description, category: s.category })),
          ai: aiSkills.map(s => ({ name: s.name, description: s.description, category: s.category })),
          productivity: productivitySkills.map(s => ({ name: s.name, description: s.description, category: s.category })),
          all: allSkills.map(s => ({ name: s.name, description: s.description, category: s.category, type: s.type })),
          total: allSkills.length,
          categories: [...new Set(allSkills.map(s => s.category))]
        });
      }

      if (method === "POST" && pathname === "/api/utility/run") {
        const body = await readBody(req);
        const skillName = String(body.skill || "").trim();
        const args = body.arguments || body.args || {};

        // Search all skill registries
        const allSkillLists = [utilitySkills, phoneSkills, webSkills, aiSkills, productivitySkills];
        for (const list of allSkillLists) {
          const skill = list.find(s => s.name === skillName);
          if (skill) {
            try {
              const result = await skill.execute(args);
              return sendJson(res, 200, skillPayload(result, { skill: skillName, type: skill.category }));
            } catch (err) {
              return sendJson(res, 500, { ok: false, error: err.message });
            }
          }
        }

        return sendJson(res, 404, { ok: false, error: `Unknown skill: ${skillName}. Use GET /api/utility/skills to list all ${utilitySkills.length + phoneSkills.length + webSkills.length + aiSkills.length + productivitySkills.length} skills.` });
      }

      // Convenience endpoints for common operations
      if (method === "GET" && pathname === "/api/utility/weather") {
        const city = urlObj.searchParams.get("city") || "Patna";
        const result = await getWeather({ city });
        return sendJson(res, 200, skillPayload(result));
      }

      if (method === "GET" && pathname === "/api/utility/news") {
        const category = urlObj.searchParams.get("category") || "general";
        const count = parseInt(urlObj.searchParams.get("count") || "5");
        const result = await getNews({ category, count });
        return sendJson(res, 200, skillPayload(result));
      }

      if (method === "POST" && pathname === "/api/utility/translate") {
        const body = await readBody(req);
        const result = await translate({ text: body.text, from: body.from || "auto", to: body.to || "en" });
        return sendJson(res, 200, skillPayload(result));
      }

      if (method === "POST" && pathname === "/api/utility/math") {
        const body = await readBody(req);
        const result = solveMath({ expression: body.expression });
        return sendJson(res, 200, skillPayload(result));
      }

      if (method === "POST" && pathname === "/api/utility/define") {
        const body = await readBody(req);
        const result = await defineWord({ word: body.word });
        return sendJson(res, 200, skillPayload(result));
      }

      if (method === "POST" && pathname === "/api/utility/convert") {
        const body = await readBody(req);
        if (body.type === "currency") {
          const result = await convertCurrency({ amount: body.amount, from: body.from, to: body.to });
          return sendJson(res, 200, skillPayload(result));
        }
        const result = convertUnit({ value: body.value, from: body.from, to: body.to });
        return sendJson(res, 200, skillPayload(result));
      }

      if (pathname === "/api/utility/stocks" && method === "GET") {
        const result = await getStockPrice({ symbol: urlObj.searchParams.get("symbol") || "" });
        return sendJson(res, result.error ? 400 : 200, skillPayload(result));
      }
      if (pathname === "/api/utility/stocks" && method === "POST") {
        const body = await readBody(req).catch(() => ({}));
        const result = await getStockPrice({ symbol: String(body.symbol || "") });
        return sendJson(res, result.error ? 400 : 200, skillPayload(result));
      }

      if (pathname === "/api/utility/wikipedia" && method === "GET") {
        const result = await getWikipediaSummary({ query: urlObj.searchParams.get("query") || "" });
        return sendJson(res, result.error ? 400 : 200, skillPayload(result));
      }
      if (pathname === "/api/utility/wikipedia" && method === "POST") {
        const body = await readBody(req).catch(() => ({}));
        const result = await getWikipediaSummary({ query: String(body.query || "") });
        return sendJson(res, result.error ? 400 : 200, skillPayload(result));
      }

      if (pathname === "/api/utility/rss" && method === "GET") {
        const result = await readRssFeed({ url: urlObj.searchParams.get("url") || "" });
        return sendJson(res, result.error ? 400 : 200, skillPayload(result));
      }
      if (pathname === "/api/utility/rss" && method === "POST") {
        const body = await readBody(req).catch(() => ({}));
        const result = await readRssFeed({ url: String(body.url || ""), count: body.count });
        return sendJson(res, result.error ? 400 : 200, skillPayload(result));
      }

      if (pathname === "/api/utility/transcript" && method === "GET") {
        const result = await getYoutubeTranscript({ url: urlObj.searchParams.get("url") || "" });
        return sendJson(res, result.error ? 400 : 200, skillPayload(result));
      }
      if (pathname === "/api/utility/transcript" && method === "POST") {
        const body = await readBody(req).catch(() => ({}));
        const result = await getYoutubeTranscript({ url: String(body.url || ""), videoId: String(body.videoId || "") });
        return sendJson(res, result.error ? 400 : 200, skillPayload(result));
      }

      if (method === "GET" && pathname === "/api/utility/fun") {
        const type = urlObj.searchParams.get("type") || "joke";
        const result = type === "fact" ? await getFact() : await getJoke();
        return sendJson(res, 200, skillPayload(result));
      }

      }

      // === PHASE 1+2 (merged PR #13): LLM, Memory, Agent Routes ===

      // Multi-model chat (unified interface)
      if (method === "POST" && pathname === "/api/llm/chat") {
        const body = await readBody(req, 100_000);
        const prompt = String(body.prompt || "").trim();
        if (!prompt) return sendJson(res, 400, { ok: false, error: "prompt required" });

        const router = getRouter();
        const availableProviders = router.getAvailableProviders();

        if (availableProviders.length === 0) {
          return sendJson(res, 503, {
            ok: false,
            error: "No explicit LLM provider/model configured. Set provider credential + model and the required spending budgets."
          });
        }

        const messages = Array.isArray(body.messages) && body.messages.length > 0
          ? body.messages
          : [{ role: "user", content: prompt }];

        // SSE streaming mode. Prime the async iterator before committing
        // headers so an initial spending/opt-in denial is a real 503, not a
        // successful HTTP 200 containing only an error event.
        if (body.stream) {
          const taskType = body.taskType || "general";
          const streamOptions = {
            taskType,
            temperature: body.temperature || 0.7,
            maxTokens: body.maxTokens || 2048,
            preferProvider: body.provider || null
          };
          let selection;
          let iterator;
          let first;
          try {
            selection = router.selectProvider(taskType, { preferProvider: body.provider || null });
            iterator = router.chatStream(messages, streamOptions)[Symbol.asyncIterator]();
            first = await iterator.next();
          } catch (err) {
            return sendModelError(res, err);
          }

          res.statusCode = 200;
          res.setHeader("Content-Type", "text/event-stream; charset=utf-8");
          res.setHeader("Cache-Control", "no-cache");
          res.setHeader("Connection", "keep-alive");
          res.setHeader("Access-Control-Allow-Origin", "*");

          const sendEvent = (event, data) => {
            res.write(`event: ${event}\n`);
            res.write(`data: ${JSON.stringify(data)}\n\n`);
          };
          sendEvent("start", { provider: selection.name, model: selection.provider.model });
          let fullContent = "";
          try {
            if (!first.done) {
              fullContent += first.value;
              sendEvent("chunk", { content: first.value });
            }
            while (!first.done) {
              first = await iterator.next();
              if (first.done) break;
              fullContent += first.value;
              sendEvent("chunk", { content: first.value });
            }
            sendEvent("done", { content: fullContent, usage: { totalChars: fullContent.length } });
          } catch (err) {
            sendEvent("error", { error: err.message, ...(err?.code ? { code: err.code } : {}) });
          }

          res.end();
          return;
        }

        try {
          const result = await router.chat(messages, {
            taskType: body.taskType || "general",
            temperature: body.temperature || 0.7,
            maxTokens: body.maxTokens || 2048,
            preferProvider: body.provider || null
          });

          // Store conversation in memory
          try {
            const memory = new MemoryEngine(store);
            await memory.rememberConversation(
              `User: ${prompt.slice(0, 100)} → AI: ${result.content.slice(0, 200)}`,
              { provider: result.provider, model: result.model, tokens: result.usage?.total_tokens }
            );
          } catch { /* non-critical */ }

          return sendJson(res, 200, {
            ok: true,
            content: result.content,
            model: result.model,
            provider: result.provider || result.routedFrom,
            usage: result.usage,
            routedFrom: result.routedFrom
          });
        } catch (err) {
          return sendModelError(res, err);
        }
      }

      // Chat with full context (memories + device state + history)
      if (method === "POST" && pathname === "/api/chat") {
        const body = await readBody(req, 100_000);
        const prompt = String(body.prompt || "").trim();
        if (!prompt) return sendJson(res, 400, { ok: false, error: "prompt required" });
        if (identity && body.deviceId && body.deviceId !== identity) return denied();
        const deviceId = identity || body.deviceId || "auto";

        const router = getRouter();
        if (router.getAvailableProviders().length === 0) {
          return sendJson(res, 503, { ok: false, error: "No explicit LLM provider/model configured; remote spending is separately default-denied" });
        }

        const memory = new MemoryEngine(store);
        const contextBuilder = new ContextBuilder(store, memory);

        const { messages, meta } = await contextBuilder.build({
          userMessage: prompt,
          deviceId,
          source: identity ? "device" : "user",
          includeMemories: body.includeMemories !== false,
          includeDeviceState: body.includeDeviceState !== false,
          includeTimeProfile: true
        });

        // Classify task type for routing
        const taskType = prompt.length > 200 || prompt.includes("?")
          ? "general"
          : "quick_command";

        try {
          const result = await router.chat(messages, {
            taskType,
            temperature: body.temperature || 0.7,
            maxTokens: body.maxTokens || 2048
          });

          // Auto-extract and store facts from conversation
          try {
            await memory.extractAndRemember(prompt, { source: "chat", deviceId });
          } catch { /* non-critical */ }

          return sendJson(res, 200, {
            ok: true,
            content: result.content,
            model: result.model,
            provider: result.provider || result.routedFrom,
            usage: result.usage,
            context: meta
          });
        } catch (err) {
          return sendModelError(res, err);
        }
      }

      // LLM router status
      if (method === "GET" && pathname === "/api/llm/status") {
        const router = getRouter();
        try {
          return sendJson(res, 200, {
            ok: true,
            ...router.getStatus(),
            spending: await getSpendingGuard().status()
          });
        } catch (error) {
          return sendModelError(res, error, 503);
        }
      }

      if (pathname.startsWith("/api/agent/")) {
      const { getAgent, getToolRegistry, getSafetyGuard, SAFETY_LEVELS } = await load("../src/agent/index.mjs");
      const { executeWithToolCalling, listAgentTools } = await load("../src/agent/tool-agent.mjs");

      // Agent execution (autonomous multi-step)
      if (method === "POST" && pathname === "/api/agent/execute") {
        const body = await readBody(req);
        const goal = String(body.goal || body.prompt || "").trim();
        if (!goal) return sendJson(res, 400, { ok: false, error: "goal required" });

        // Use native tool calling agent (OpenAI/Anthropic function calling)
        const result = await executeWithToolCalling(store, {
          goal,
          deviceId: body.deviceId || identity || "auto",
          source: identity ? "device" : "user"
        });

        return sendJson(res, 200, { ok: result.success !== false, ...result });
      }

      // Native tool calling agent — list available tools
      if (method === "GET" && pathname === "/api/agent/tool-calling") {
        const tools = listAgentTools();
        return sendJson(res, 200, { ok: true, ...tools });
      }

      // Agent tools list
      if (method === "GET" && pathname === "/api/agent/tools") {
        const tools = getToolRegistry();
        return sendJson(res, 200, {
          ok: true,
          tools: tools.list().map(t => ({
            name: t.name,
            category: t.category,
            description: t.description,
            sensitive: t.sensitive,
            requiresUnlock: t.requiresUnlock
          })),
          total: tools.list().length
        });
      }

      // Safety guard status
      if (method === "GET" && pathname === "/api/agent/safety") {
        const guard = getSafetyGuard(store);
        return sendJson(res, 200, {
          ok: true,
          stats: guard.getStats(),
          auditLog: guard.getAuditLog(20)
        });
      }

      // Autonomous screenshot → tap loops are not exposed without a distinct
      // approval grant. Exact UI actions can still use /api/command + approval.
      if (method === "POST" && (pathname === "/api/agent/computer-use" || pathname === "/api/agent/youtube")) {
        return sendJson(res, 409, {
          ok: false,
          status: "approval_required",
          error: "Autonomous screenshot-driven UI execution is disabled. Submit an exact command through /api/command and approve it explicitly; use a normal YouTube search handoff instead of auto-play."
        });
      }

      }

      if (pathname.startsWith("/api/agent/inspect")) {
      // ============ LIVE PAGE INSPECTION ============
      const { inspectPage, getLinks, getImages, getPageText, getElementInfo, getForms, getPageMeta, getPageStructure, comparePages, monitorPage, runInspectTool, INSPECT_TOOLS } = await load("../src/agent/inspect.mjs");


      // Inspect any web page
      if (method === "POST" && pathname === "/api/agent/inspect") {
        const body = await readBody(req);
        const url = String(body.url || "").trim();
        if (!url) return sendJson(res, 400, { ok: false, error: "url required" });

        try {
          const result = await inspectPage(url, { maxText: body.maxText || 5000 });
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Extract links from a page
      if (method === "POST" && pathname === "/api/agent/inspect/links") {
        const body = await readBody(req);
        const url = String(body.url || "").trim();
        if (!url) return sendJson(res, 400, { ok: false, error: "url required" });
        try {
          const result = await getLinks(url);
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Extract images from a page
      if (method === "POST" && pathname === "/api/agent/inspect/images") {
        const body = await readBody(req);
        const url = String(body.url || "").trim();
        if (!url) return sendJson(res, 400, { ok: false, error: "url required" });
        try {
          const result = await getImages(url);
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Extract text from a page
      if (method === "POST" && pathname === "/api/agent/inspect/text") {
        const body = await readBody(req);
        const url = String(body.url || "").trim();
        if (!url) return sendJson(res, 400, { ok: false, error: "url required" });
        try {
          const result = await getPageText(url);
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Find specific elements on a page
      if (method === "POST" && pathname === "/api/agent/inspect/element") {
        const body = await readBody(req);
        const url = String(body.url || "").trim();
        const selector = String(body.selector || "").trim();
        if (!url || !selector) return sendJson(res, 400, { ok: false, error: "url and selector required" });
        try {
          const result = await getElementInfo(url, selector);
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Extract forms from a page
      if (method === "POST" && pathname === "/api/agent/inspect/forms") {
        const body = await readBody(req);
        const url = String(body.url || "").trim();
        if (!url) return sendJson(res, 400, { ok: false, error: "url required" });
        try {
          const result = await getForms(url);
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Extract meta tags from a page
      if (method === "POST" && pathname === "/api/agent/inspect/meta") {
        const body = await readBody(req);
        const url = String(body.url || "").trim();
        if (!url) return sendJson(res, 400, { ok: false, error: "url required" });
        try {
          const result = await getPageMeta(url);
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Get page structure
      if (method === "POST" && pathname === "/api/agent/inspect/structure") {
        const body = await readBody(req);
        const url = String(body.url || "").trim();
        if (!url) return sendJson(res, 400, { ok: false, error: "url required" });
        try {
          const result = await getPageStructure(url);
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Compare two pages
      if (method === "POST" && pathname === "/api/agent/inspect/compare") {
        const body = await readBody(req);
        const url1 = String(body.url1 || "").trim();
        const url2 = String(body.url2 || "").trim();
        if (!url1 || !url2) return sendJson(res, 400, { ok: false, error: "url1 and url2 required" });
        try {
          const result = await comparePages(url1, url2);
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // List available inspect tools
      if (method === "GET" && pathname === "/api/agent/inspect/tools") {
        return sendJson(res, 200, { ok: true, tools: INSPECT_TOOLS });
      }

      }

      if (pathname.startsWith("/api/agent/browser")) {
      const { resolveUrl, openInBrowser, searchAndOpen, findOnPage, scrollPage, browserNavigate, manageTabs, getHistory, getBookmarks, addBookmark, removeBookmark, searchHistory, runBrowserTool, BROWSER_TOOLS } = await load("../src/agent/browser-control.mjs");


      // Resolve natural language to URL
      if (method === "POST" && pathname === "/api/agent/browser/resolve") {
        const body = await readBody(req);
        const query = String(body.query || "").trim();
        if (!query) return sendJson(res, 400, { ok: false, error: "query required" });
        try {
          const result = await resolveUrl(query, { userId: identity || null });
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Open URL in browser
      if (method === "POST" && pathname === "/api/agent/browser/open") {
        const body = await readBody(req);
        const url = String(body.url || "").trim();
        if (!url) return sendJson(res, 400, { ok: false, error: "url required" });
        try {
          const result = await openInBrowser(store, url, { userId: identity || null, deviceId: body.deviceId || "auto" });
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Search and open best result
      if (method === "POST" && pathname === "/api/agent/browser/search") {
        const body = await readBody(req);
        const query = String(body.query || "").trim();
        if (!query) return sendJson(res, 400, { ok: false, error: "query required" });
        try {
          const result = await searchAndOpen(store, query, { userId: identity || null, deviceId: body.deviceId || "auto" });
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Find text on page
      if (method === "POST" && pathname === "/api/agent/browser/find") {
        const body = await readBody(req);
        const text = String(body.text || "").trim();
        if (!text) return sendJson(res, 400, { ok: false, error: "text required" });
        try {
          const result = await findOnPage(store, text, { deviceId: body.deviceId || "auto" });
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Scroll page
      if (method === "POST" && pathname === "/api/agent/browser/scroll") {
        const body = await readBody(req);
        const direction = String(body.direction || "down").trim();
        try {
          const result = await scrollPage(store, direction, { deviceId: body.deviceId || "auto" });
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Browser back/forward
      if (method === "POST" && pathname === "/api/agent/browser/navigate") {
        const body = await readBody(req);
        const action = String(body.action || "back").trim();
        try {
          const result = await browserNavigate(store, action, { deviceId: body.deviceId || "auto" });
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Manage tabs
      if (method === "POST" && pathname === "/api/agent/browser/tabs") {
        const body = await readBody(req);
        const action = String(body.action || "new").trim();
        try {
          const result = await manageTabs(store, action, { url: body.url || null, deviceId: body.deviceId || "auto" });
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Get browsing history (user account)
      if (method === "GET" && pathname === "/api/agent/browser/history") {
        if (!identity) return sendJson(res, 401, { ok: false, error: "Login required" });
        try {
          const limit = parseInt(new URL(req.url, "http://localhost").searchParams.get("limit") || "20");
          const result = await getHistory(store, identity, { limit });
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Get bookmarks (user account)
      if (method === "GET" && pathname === "/api/agent/browser/bookmarks") {
        if (!identity) return sendJson(res, 401, { ok: false, error: "Login required" });
        try {
          const result = await getBookmarks(store, identity);
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Add bookmark (user account)
      if (method === "POST" && pathname === "/api/agent/browser/bookmarks") {
        if (!identity) return sendJson(res, 401, { ok: false, error: "Login required" });
        const body = await readBody(req);
        const url = String(body.url || "").trim();
        if (!url) return sendJson(res, 400, { ok: false, error: "url required" });
        try {
          const result = await addBookmark(store, identity, { url, title: body.title || "", tags: body.tags || [] });
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Remove bookmark (user account)
      if (method === "DELETE" && pathname === "/api/agent/browser/bookmarks") {
        if (!identity) return sendJson(res, 401, { ok: false, error: "Login required" });
        const body = await readBody(req);
        const url = String(body.url || "").trim();
        if (!url) return sendJson(res, 400, { ok: false, error: "url required" });
        try {
          const result = await removeBookmark(store, identity, url);
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // Search history (user account)
      if (method === "POST" && pathname === "/api/agent/browser/history/search") {
        if (!identity) return sendJson(res, 401, { ok: false, error: "Login required" });
        const body = await readBody(req);
        const query = String(body.query || "").trim();
        if (!query) return sendJson(res, 400, { ok: false, error: "query required" });
        try {
          const result = await searchHistory(store, identity, query);
          return sendJson(res, 200, result);
        } catch (err) {
          return sendJson(res, 500, { ok: false, error: err.message });
        }
      }

      // List browser tools
      if (method === "GET" && pathname === "/api/agent/browser/tools") {
        return sendJson(res, 200, { ok: true, tools: BROWSER_TOOLS });
      }

      }

      // Memory: store a fact/preference
      if (method === "POST" && pathname === "/api/memory/remember") {
        const body = await readBody(req);
        const content = String(body.content || "").trim();
        if (!content) return sendJson(res, 400, { ok: false, error: "content required" });

        const memory = new MemoryEngine(store);
        const result = await memory.remember({
          type: body.type || MEMORY_TYPES.FACT,
          content,
          metadata: body.metadata || {},
          importance: body.importance || 5,
          tags: body.tags || [],
          deviceId: body.deviceId || null,
          source: identity ? "device" : "user"
        });

        return sendJson(res, 200, { ok: true, memory: result });
      }

      // Memory: recall/search
      if (method === "POST" && pathname === "/api/memory/recall") {
        const body = await readBody(req);
        const query = String(body.query || "").trim();

        const memory = new MemoryEngine(store);
        const results = await memory.recall(query, {
          limit: body.limit || 10,
          type: body.type || null,
          deviceId: body.deviceId || null,
          minImportance: body.minImportance || 1,
          includeConversations: Boolean(body.includeConversations)
        });

        return sendJson(res, 200, { ok: true, memories: results, count: results.length });
      }

      // Memory: stats
      if (method === "GET" && pathname === "/api/memory/stats") {
        const memory = new MemoryEngine(store);
        const stats = await memory.stats();
        return sendJson(res, 200, { ok: true, stats });
      }

      // Memory: delete a memory
      if (method === "DELETE" && pathname === "/api/memory/delete") {
        const urlParams = new URL(req.url, "http://localhost").searchParams;
        const memoryId = urlParams.get("id");
        if (!memoryId) return sendJson(res, 400, { ok: false, error: "id required" });

        const memory = new MemoryEngine(store);
        await memory.forget(memoryId);
        return sendJson(res, 200, { ok: true });
      }

      // Context preview (what would be sent to LLM)
      if (method === "POST" && pathname === "/api/context/preview") {
        const body = await readBody(req);
        const memory = new MemoryEngine(store);
        const builder = new ContextBuilder(store, memory);

        const result = await builder.build({
          userMessage: body.message || "Hello",
          deviceId: body.deviceId || "auto",
          source: "user",
          includeMemories: body.includeMemories !== false,
          includeDeviceState: body.includeDeviceState !== false,
          includeTimeProfile: body.includeTimeProfile !== false
        });

        return sendJson(res, 200, {
          ok: true,
          messages: result.messages,
          meta: result.meta
        });
      }

      return sendJson(res, 404, { ok: false, error: `Not found: ${method} ${pathname}` });
    } catch (err) {
      const status = Number.isInteger(err?.status) ? err.status : 500;
      return sendJson(res, status, {
        ok: false,
        error: err?.message || "Internal server error",
        ...(err?.code ? { code: err.code } : {})
      });
    }
  };
}

const defaultHandler = createApiHandler();
export default defaultHandler;
