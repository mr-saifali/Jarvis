/**
 * Normalised provider HTTP errors for MARCUS.
 *
 * Provider bodies (Gemini/OpenAI/Anthropic) stay in `message` for local logs and
 * traces, but carry a stable `code`, HTTP `status` and an optional bounded
 * `retryAfterMs` so callers can retry calmly and show friendly phone copy.
 */
import { ModelUnavailable } from "./models.mjs";

const MAX_RETRY_AFTER_MS = 60_000;

/** Pull the human-readable message out of a provider error body. */
export function providerErrorText(bodyText, status) {
  const text = String(bodyText || "").trim();
  if (!text) return `HTTP ${status}`;
  try {
    const data = JSON.parse(text);
    return String(data?.error?.message || data?.message || data?.raw || text);
  } catch {
    return text;
  }
}

/**
 * Best-effort retry hint: `Retry-After` header (seconds or HTTP date) or
 * Gemini's `RetryInfo.retryDelay: "12s"` detail. Returns milliseconds or null.
 */
export function parseRetryAfterMs(headerValue = null, bodyText = "") {
  let ms = null;
  const header = String(headerValue || "").trim();
  if (header) {
    const seconds = Number(header);
    if (Number.isFinite(seconds) && seconds >= 0) {
      ms = seconds * 1000;
    } else {
      const dateMs = Date.parse(header);
      if (Number.isFinite(dateMs)) ms = Math.max(0, dateMs - Date.now());
    }
  }
  if (ms === null && bodyText) {
    const match = String(bodyText).match(/"retryDelay"\s*:\s*"(\d+(?:\.\d+)?)s"/i);
    if (match) ms = Math.round(Number(match[1]) * 1000);
  }
  if (ms === null || !Number.isFinite(ms)) return null;
  return Math.min(Math.max(0, Math.round(ms)), MAX_RETRY_AFTER_MS);
}

/**
 * Build a ModelUnavailable for a non-2xx provider response.
 * Message shape stays `${label} ${status}: ${bodyText}` so existing traces and
 * diagnostics keep working.
 */
export function modelHttpError({ label, status, bodyText = "", headers = null }) {
  const code = status === 429 ? "RATE_LIMITED" : status === 503 ? "PROVIDER_UNAVAILABLE" : undefined;
  const headerValue = headers && typeof headers.get === "function" ? headers.get("retry-after") : null;
  const retryAfterMs = code ? parseRetryAfterMs(headerValue, bodyText) : null;
  return new ModelUnavailable(`${label} ${status}: ${providerErrorText(bodyText, status)}`, {
    code,
    status,
    retryAfterMs
  });
}

const QUOTA_CODES = new Set([
  "RATE_LIMITED",
  "QUOTA_EXCEEDED",
  // Local spending-guard budget caps are also a temporary "quota" for the user.
  "REQUEST_DAY_LIMIT",
  "REQUEST_MONTH_LIMIT",
  "TOKEN_DAY_LIMIT",
  "TOKEN_MONTH_LIMIT",
  "USD_REQUEST_LIMIT",
  "USD_DAY_LIMIT",
  "USD_MONTH_LIMIT",
  "INPUT_TOKEN_LIMIT",
  "OUTPUT_TOKEN_LIMIT"
]);

/** True for temporary provider quota/rate-limit or local budget-cap failures. */
export function isRateLimited(error) {
  if (!error) return false;
  if (QUOTA_CODES.has(error.code)) return true;
  if (Number(error.status) === 429) return true;
  return /\b429\b|rate limit|quota|RESOURCE_EXHAUSTED/i.test(String(error.message || ""));
}
