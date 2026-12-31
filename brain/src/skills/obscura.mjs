/**
 * MARCUS — Obscura integration for the agent's internet reads/searches.
 *
 * The in-app Chrome/WebView browser stays exactly as-is for Saif's visible
 * browsing, multi-screen panes and logged-in workflows. Agent web_search and
 * read_web_page can instead use a self-hosted Obscura Rust engine (~10× faster
 * page loads than headless Chrome, stealth/tracker blocking built in), with
 * automatic fallback to DuckDuckGo + fetchPublic when Obscura isn't available.
 *
 * Env:
 *   OBSCURA_BIN         path to the `obscura` binary (CLI mode, local/Docker Brain)
 *   OBSCURA_CDP_URL     ws://host:9222 (CDP mode, optional)
 *   OBSCURA_CDP_TOKEN   optional CDP auth token
 *   OBSCURA_TIMEOUT_MS  per-fetch timeout (default 8000)
 *
 * Vercel serverless cannot ship/run the native Rust binary; leave these unset there.
 */
import { spawn } from "node:child_process";
import { fetchPublic } from "../security/public-fetch.mjs";

const MAX_OUTPUT = 2_000_000;
const PRIVATE_URL = /^https?:\/\/(?:localhost|127\.|10\.|192\.168\.|169\.254\.|172\.(?:1[6-9]|2\d|3[01])\.|\[?::1\]?)/i;

export function obscuraStatus(env = process.env) {
  const bin = String(env.OBSCURA_BIN || "").trim();
  const cdp = String(env.OBSCURA_CDP_URL || "").trim();
  const mode = bin ? "cli" : cdp ? "cdp" : "off";
  return {
    ok: true,
    enabled: mode !== "off",
    mode,
    binary: mode === "cli" ? bin : undefined,
    cdpUrl: mode === "cdp" ? cdp.replace(/\/\/([^@]+)@/, "//<redacted>@") : undefined,
    timeoutMs: Math.min(30_000, Math.max(1_000, Number(env.OBSCURA_TIMEOUT_MS) || 8_000)),
    note: "Agent searches/reads only; in-app Chrome/WebView browser is unchanged."
  };
}

function assertPublicUrl(url) {
  const s = String(url || "").trim();
  if (!/^https?:\/\//i.test(s)) return "Only http(s) URLs are allowed";
  if (PRIVATE_URL.test(s)) return "Private/internal URLs are blocked (Obscura SSRF guard)";
  return null;
}

/** Run `obscura fetch <url> --dump <html|text>` with a hard timeout and byte cap. */
async function cliFetch(url, { env, dump = "html", timeoutMs }) {
  const bin = String(env.OBSCURA_BIN || "obscura").trim();
  const secs = Math.max(1, Math.ceil(timeoutMs / 1000));
  const args = ["fetch", url, "--dump", dump, "--timeout", String(secs)];
  return new Promise((resolve) => {
    const child = spawn(bin, args, { stdio: ["ignore", "pipe", "pipe"], env });
    let out = "";
    let err = "";
    let done = false;
    const finish = (ok, reason = "") => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      if (ok) resolve({ ok: true, text: out.slice(0, MAX_OUTPUT), engine: "obscura-cli" });
      else resolve({ ok: false, reason: reason || err.slice(0, 300) });
    };
    const timer = setTimeout(() => { child.kill("SIGKILL"); finish(false, "Obscura timeout"); }, timeoutMs + 500);
    child.stdout.on("data", (chunk) => {
      if (out.length < MAX_OUTPUT) out += chunk.toString("utf8");
      else child.kill("SIGKILL");
    });
    child.stderr.on("data", (chunk) => { err += chunk.toString("utf8").slice(0, 1000); });
    child.on("error", (e) => finish(false, e.message));
    child.on("close", (code) => finish(code === 0 && out.trim().length > 0, `Obscura exit ${code}`));
  });
}

/** Minimal CDP client for an Obscura `serve --port 9222` endpoint. */
async function cdpFetch(url, { env, timeoutMs }) {
  const endpoint = String(env.OBSCURA_CDP_URL || "").trim();
  const versionUrl = endpoint.replace(/^ws/, "http").replace(/\/devtools\/browser.*$/, "") + "/json/version";
  const headers = env.OBSCURA_CDP_TOKEN ? { authorization: `Bearer ${env.OBSCURA_CDP_TOKEN}` } : {};
  const version = await fetchPublic(versionUrl, { timeoutMs, headers }).then((r) => r.json());
  const wsUrl = version?.webSocketDebuggerUrl || endpoint;
  if (typeof WebSocket === "undefined") return { ok: false, reason: "WebSocket unavailable in this Node runtime" };
  return new Promise((resolve) => {
    const ws = new WebSocket(wsUrl, headers);
    const timer = setTimeout(() => { try { ws.close(); } catch {} resolve({ ok: false, reason: "Obscura CDP timeout" }); }, timeoutMs + 500);
    let id = 0;
    const pending = new Map();
    ws.addEventListener("message", (ev) => {
      try {
        const msg = JSON.parse(ev.data);
        if (msg.id && pending.has(msg.id)) {
          const p = pending.get(msg.id);
          pending.delete(msg.id);
          if (msg.error) p.rej(new Error(msg.error.message || "CDP error")); else p.res(msg.result);
        }
      } catch { /* ignore non-JSON frames */ }
    });
    ws.addEventListener("error", () => { clearTimeout(timer); resolve({ ok: false, reason: "Obscura CDP socket error" }); });
    ws.addEventListener("open", async () => {
      try {
        const { targetId } = await send("Target.createTarget", { url });
        const { sessionId } = await send("Target.attachToTarget", { targetId, flatten: true });
        // Wait for load via Runtime.evaluate polling, then read rendered HTML.
        let html = "";
        const deadline = Date.now() + timeoutMs;
        while (Date.now() < deadline) {
          const r = await send("Runtime.evaluate", { expression: "document.documentElement.outerHTML", returnByValue: true }, sessionId);
          html = String(r?.result?.value || "");
          if (html.length > 100) break;
          await new Promise((r2) => setTimeout(r2, 60));
        }
        await send("Target.closeTarget", { targetId }).catch(() => {});
        clearTimeout(timer);
        ws.close();
        resolve(html ? { ok: true, text: html.slice(0, MAX_OUTPUT), engine: "obscura-cdp" } : { ok: false, reason: "Obscura returned empty page" });
      } catch (e) {
        clearTimeout(timer); try { ws.close(); } catch {}
        resolve({ ok: false, reason: e.message });
      }
    });
    function send(method, params, sessionId) {
      const n = ++id;
      return new Promise((res, rej) => {
        pending.set(n, { res, rej });
        ws.send(JSON.stringify({ id: n, method, params, ...(sessionId ? { sessionId } : {}) }));
      });
    }
  });
}

export async function obscuraFetch(url, { env = process.env, dump = "html" } = {}) {
  const status = obscuraStatus(env);
  if (!status.enabled) return { ok: false, reason: "Obscura not configured" };
  const bad = assertPublicUrl(url);
  if (bad) return { ok: false, reason: bad };
  const started = Date.now();
  try {
    const r = status.mode === "cli"
      ? await cliFetch(url, { env, dump, timeoutMs: status.timeoutMs })
      : await cdpFetch(url, { env, timeoutMs: status.timeoutMs });
    return { ...r, ms: Date.now() - started };
  } catch (e) {
    return { ok: false, reason: String(e.message || e).slice(0, 200), ms: Date.now() - started };
  }
}
