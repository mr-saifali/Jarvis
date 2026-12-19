import crypto from "node:crypto";
import { safeTerminalError, TerminalError, TERMINAL_LIMITS } from "./contracts.mjs";

function sendJson(res, status, payload, requestId = null) {
  res.statusCode = status;
  res.setHeader("Content-Type", "application/json; charset=utf-8");
  res.setHeader("Cache-Control", "no-store");
  res.setHeader("X-Content-Type-Options", "nosniff");
  res.setHeader("Referrer-Policy", "no-referrer");
  if (requestId) res.setHeader("X-Jarvis-Request-Id", requestId);
  res.end(JSON.stringify(payload));
}

function tokenMatches(req, expected) {
  const header = String(req.headers?.authorization || "");
  const supplied = header.startsWith("Bearer ") ? header.slice(7) : "";
  if (!expected || supplied.length !== expected.length || supplied.length > 512) return false;
  return crypto.timingSafeEqual(Buffer.from(supplied), Buffer.from(expected));
}

async function readJson(req, maxBytes = 32_000) {
  if (req.body && typeof req.body === "object") {
    if (Buffer.byteLength(JSON.stringify(req.body), "utf8") > maxBytes) {
      throw new TerminalError("BODY_TOO_LARGE", "Request body is too large.", 413);
    }
    return req.body;
  }
  if (typeof req.body === "string") {
    if (Buffer.byteLength(req.body, "utf8") > maxBytes) throw new TerminalError("BODY_TOO_LARGE", "Request body is too large.", 413);
    try { return JSON.parse(req.body); } catch { throw new TerminalError("INVALID_JSON", "Request body must be valid JSON."); }
  }
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    const buffer = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
    size += buffer.length;
    if (size > maxBytes) throw new TerminalError("BODY_TOO_LARGE", "Request body is too large.", 413);
    chunks.push(buffer);
  }
  const text = Buffer.concat(chunks).toString("utf8").trim();
  if (!text) return {};
  try { return JSON.parse(text); } catch { throw new TerminalError("INVALID_JSON", "Request body must be valid JSON."); }
}

function pathParts(pathname) {
  const match = pathname.match(/^\/v1\/sessions\/([^/]+)(?:\/(input|output|reconnect|resize|destroy))?$/);
  if (!match) return null;
  try {
    return { sessionId: decodeURIComponent(match[1]), action: match[2] || null };
  } catch {
    return null;
  }
}

/**
 * Trusted backend-to-worker HTTP contract. The worker token is never intended
 * for an APK or browser. The backend must derive x-jarvis-owner only after its
 * own device/user authentication; this handler deliberately never accepts an
 * owner from JSON or query parameters.
 */
export function createTerminalWorkerHandler({ service, adapter, env = process.env, audit = null }) {
  if (!service || !adapter) throw new Error("Terminal service and adapter are required.");
  const workerToken = String(env.JARVIS_TERMINAL_WORKER_TOKEN || "");
  const requireHttps = env.JARVIS_TERMINAL_REQUIRE_HTTPS !== "false";
  const trustProxy = env.JARVIS_TERMINAL_TRUST_PROXY === "true";

  return async function handler(req, res) {
    const requestId = crypto.randomUUID();
    const url = new URL(req.url || "/", "https://terminal-worker.invalid");
    const pathname = url.pathname.replace(/\/+$/, "") || "/";
    const method = String(req.method || "GET").toUpperCase();
    const auditEvent = (operation, owner, sessionId, status) => {
      if (typeof audit !== "function") return;
      try {
        audit({
          requestId,
          operation,
          owner: owner || null,
          sessionId: sessionId || null,
          status,
          at: new Date().toISOString()
        });
      } catch {}
    };

    if (method === "GET" && pathname === "/health") {
      return sendJson(res, 200, {
        ok: true,
        service: "jarvis-terminal-worker",
        liveVerified: false,
        note: "Health response is not a provider, isolation, or PTY execution proof."
      }, requestId);
    }

    const forwardedProto = trustProxy
      ? String(req.headers["x-forwarded-proto"] || "").split(",")[0].trim().toLowerCase()
      : "";
    const secureTransport = req.socket?.encrypted === true || (trustProxy && forwardedProto === "https");
    if (requireHttps && !secureTransport) {
      auditEvent("https", null, null, 421);
      return sendJson(res, 421, { ok: false, code: "HTTPS_REQUIRED", error: "HTTPS is required for terminal worker requests." }, requestId);
    }
    if (!tokenMatches(req, workerToken)) {
      auditEvent("auth", null, null, 401);
      return sendJson(res, 401, { ok: false, code: "WORKER_AUTH_REQUIRED", error: "Worker authorization required." }, requestId);
    }

    const owner = String(req.headers["x-jarvis-owner"] || "").trim();
    const parts = pathParts(pathname);
    let operation = "unknown";
    let sessionId = parts?.sessionId || null;
    try {
      if (method === "GET" && pathname === "/v1/status") {
        operation = "status";
        const result = { ...adapter.status(), limits: TERMINAL_LIMITS };
        auditEvent(operation, null, null, 200);
        return sendJson(res, 200, result, requestId);
      }
      if (!owner) {
        return sendJson(res, 401, { ok: false, code: "OWNER_REQUIRED", error: "Trusted owner identity is required." }, requestId);
      }
      if (method === "POST" && pathname === "/v1/sessions") {
        operation = "create";
        const body = await readJson(req);
        const result = await service.createSession({ owner, body });
        auditEvent(operation, owner, result.session?.id, result.status || (result.ok ? 200 : 502));
        return sendJson(res, result.status || (result.ok ? 200 : 502), result, requestId);
      }
      if (method === "GET" && pathname === "/v1/sessions") {
        operation = "list";
        const result = await service.listSessions({ owner });
        auditEvent(operation, owner, null, 200);
        return sendJson(res, 200, result, requestId);
      }
      if (!parts) {
        return sendJson(res, 404, { ok: false, code: "NOT_FOUND", error: "Terminal route was not found." }, requestId);
      }
      if (method === "GET" && !parts.action) {
        operation = "get";
        const result = await service.getSession({ owner, sessionId });
        auditEvent(operation, owner, sessionId, 200);
        return sendJson(res, 200, result, requestId);
      }
      if (method === "GET" && parts.action === "output") {
        operation = "output";
        const result = await service.pollOutput({
          owner,
          sessionId,
          after: url.searchParams.get("after") || 0,
          limit: url.searchParams.get("limit") || TERMINAL_LIMITS.maxPollChunks
        });
        auditEvent(operation, owner, sessionId, 200);
        return sendJson(res, 200, result, requestId);
      }
      if (method === "POST" && ["input", "reconnect", "resize", "destroy"].includes(parts.action)) {
        operation = parts.action;
        const body = await readJson(req);
        // Never honor a caller's model/source assertion. Only the trusted
        // backend's explicit user-consent flow may reach this route.
        if (parts.action === "input" && body.source !== undefined && body.source !== "user") {
          return sendJson(res, 403, { ok: false, code: "MODEL_TERMINAL_INPUT_DISABLED", error: "Model-proposed terminal input is disabled." }, requestId);
        }
        const args = { owner, sessionId, body: { ...body, ...(parts.action === "input" ? { source: "user" } : {}) } };
        const result = parts.action === "input"
          ? await service.sendInput(args)
          : parts.action === "reconnect"
            ? await service.reconnectSession(args)
            : parts.action === "resize"
              ? await service.resizeSession(args)
              : await service.destroySession(args);
        auditEvent(operation, owner, sessionId, result.status || (result.ok ? 200 : 502));
        return sendJson(res, result.status || (result.ok ? 200 : 502), result, requestId);
      }
      if (method === "DELETE" && !parts.action) {
        operation = "destroy";
        const body = await readJson(req);
        const result = await service.destroySession({ owner, sessionId, body });
        auditEvent(operation, owner, sessionId, result.status || (result.ok ? 200 : 502));
        return sendJson(res, result.status || (result.ok ? 200 : 502), result, requestId);
      }
      return sendJson(res, 405, { ok: false, code: "METHOD_NOT_ALLOWED", error: "Method is not allowed for this terminal route." }, requestId);
    } catch (error) {
      const safe = safeTerminalError(error);
      const status = Number.isInteger(error?.status) && error.status >= 400 && error.status < 600 ? error.status : 500;
      auditEvent(operation, owner || null, sessionId, status);
      return sendJson(res, status, {
        ok: false,
        code: safe.code || "TERMINAL_ERROR",
        error: status < 500 ? safe.error : "Terminal request could not be completed. No execution or cleanup is assumed."
      }, requestId);
    }
  };
}
