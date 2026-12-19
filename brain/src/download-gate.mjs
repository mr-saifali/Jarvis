import crypto from "node:crypto";

const WINDOW_MS = 15 * 60 * 1000;
const MAX_ATTEMPTS = 5;
const SESSION_MS = 12 * 60 * 60 * 1000;
const COOKIE_NAME = "jarvis_download";

function requestKey(req) {
  const forwarded = req.headers?.["x-forwarded-for"];
  const firstForwarded = Array.isArray(forwarded) ? forwarded[0] : forwarded;
  const address = String(firstForwarded || req.socket?.remoteAddress || "unknown")
    .split(",")[0]
    .trim();
  // Do not retain raw IP addresses in the in-memory rate-limit map.
  return crypto.createHash("sha256").update(address).digest("hex");
}

function digest(value) {
  return crypto.createHash("sha256").update(String(value || "")).digest();
}

function safeEqual(left, right) {
  return crypto.timingSafeEqual(digest(left), digest(right));
}

function readCookie(req, name) {
  const header = req.headers?.cookie || "";
  for (const part of String(header).split(";")) {
    const separator = part.indexOf("=");
    if (separator < 0) continue;
    if (part.slice(0, separator).trim() === name) {
      try { return decodeURIComponent(part.slice(separator + 1).trim()); } catch { return ""; }
    }
  }
  return "";
}

/**
 * Dependency-free APK gate. The password stays on the server. A successful
 * login receives an expiring HMAC cookie, so separate serverless instances can
 * verify it without shared session storage. Rate limiting is best-effort per
 * instance and is not presented as a substitute for platform abuse protection.
 */
export function createDownloadGate({
  password = process.env.JARVIS_DOWNLOAD_PASSWORD || "",
  now = () => Date.now()
} = {}) {
  const attempts = new Map();
  let lastPruneAt = 0;

  function signature(payload) {
    return crypto.createHmac("sha256", password).update(payload).digest("base64url");
  }

  function verify(req, candidate) {
    const timestamp = now();
    if (!password) return { status: 503, body: { ok: false, error: "Download access is not configured." } };
    if (timestamp - lastPruneAt >= WINDOW_MS) {
      for (const [key, value] of attempts) {
        if (timestamp - value.startedAt >= WINDOW_MS) attempts.delete(key);
      }
      lastPruneAt = timestamp;
    }

    const key = requestKey(req);
    const previous = attempts.get(key);
    const current = previous && timestamp - previous.startedAt < WINDOW_MS
      ? previous
      : { count: 0, startedAt: timestamp };
    if (current.count >= MAX_ATTEMPTS) {
      return { status: 429, body: { ok: false, error: "Too many attempts. Try again in 15 minutes." } };
    }
    if (!safeEqual(candidate, password)) {
      attempts.set(key, { count: current.count + 1, startedAt: current.startedAt });
      return { status: 401, body: { ok: false, error: "Incorrect password." } };
    }

    attempts.delete(key);
    const expiresAt = timestamp + SESSION_MS;
    const payload = `${expiresAt}.${key}`;
    return {
      status: 200,
      body: { ok: true },
      token: `${payload}.${signature(payload)}`
    };
  }

  function authorize(req) {
    if (!password) return false;
    const token = readCookie(req, COOKIE_NAME);
    const parts = token.split(".");
    if (parts.length !== 3) return false;
    const [expires, key, providedSignature] = parts;
    const expiresAt = Number(expires);
    if (!Number.isSafeInteger(expiresAt) || expiresAt <= now()) return false;
    if (!/^[a-f0-9]{64}$/.test(key) || key !== requestKey(req)) return false;
    const payload = `${expires}.${key}`;
    return safeEqual(providedSignature, signature(payload));
  }

  function cookie(req, token) {
    const forwardedProto = req.headers?.["x-forwarded-proto"];
    const secure = req.socket?.encrypted || forwardedProto === "https" || Boolean(process.env.VERCEL);
    return `${COOKIE_NAME}=${encodeURIComponent(token)}; Path=/api/download-apk; HttpOnly; SameSite=Strict; Max-Age=${Math.floor(SESSION_MS / 1000)}${secure ? "; Secure" : ""}`;
  }

  return { verify, authorize, cookie };
}
