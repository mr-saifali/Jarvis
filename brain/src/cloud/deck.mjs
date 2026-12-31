/**
 * Cloud Deck: cloud-hosted screen elements ("cards") with tiny cached JSON
 * payloads. Saif can add/reorder elements from voice or settings without
 * shipping a new APK — heavy work stays on the Brain, phone only renders small
 * cached cards (bounded, offline-friendly, 0 Brain tokens to display).
 */
import { founderBoard } from "../founder/board.mjs";
import { sandboxProviderStatus } from "../sandbox/terminal.mjs";
import { githubStatus } from "../github/github-agent.mjs";

export const DECK_LIMITS = Object.freeze({ maxCards: 12, maxTitle: 60, maxPayloadChars: 8_000, maxRefreshSec: 86_400 });

export const DEFAULT_CARDS = Object.freeze([
  { id: "founder", title: "Founder board", endpoint: "/api/founder/board", refreshSec: 600, source: "cloud" },
  { id: "github", title: "GitHub PRs", endpoint: "/api/github/prs", refreshSec: 600, source: "cloud" },
  { id: "sandbox", title: "Sandbox status", endpoint: "/api/sandbox/status", refreshSec: 900, source: "cloud" },
  { id: "devreadiness", title: "Voice dev readiness", endpoint: "/api/github/status", refreshSec: 1800, source: "cloud" },
  { id: "roi", title: "Aaj kharch vs kaam (ROI)", endpoint: "/api/roi/digest", refreshSec: 600, source: "cloud" },
  { id: "arena", title: "Arena Usage & balance", endpoint: "/api/arena/usage", refreshSec: 900, source: "cloud" }
]);

export const ENDPOINT_ALLOWLIST = Object.freeze({
  "/api/founder/board": "founder",
  "/api/github/prs": "github",
  "/api/github/status": "devreadiness",
  "/api/sandbox/status": "sandbox",
  "/api/briefing": "briefing",
  "/api/models/status": "models",
  "/api/spending/status": "spending",
  "/api/capabilities/expansion": "capabilities",
  "/api/abilities": "abilities",
  "/api/roi/digest": "roi",
  "/api/arena/usage": "arena"
});

export function deckProblem(code, message, status = 400) {
  const e = new Error(message);
  e.code = code;
  e.status = status;
  return e;
}

export function validateCard(card) {
  if (!card || typeof card !== "object") throw deckProblem("INVALID_CARD", "Card must be an object.");
  const id = String(card.id || "").trim().toLowerCase();
  const title = String(card.title || "").trim();
  const endpoint = String(card.endpoint || "").trim();
  const refreshSec = Number(card.refreshSec ?? 600);
  if (!/^[a-z0-9][a-z0-9_-]{0,40}$/.test(id)) throw deckProblem("INVALID_CARD_ID", "Card id must be letters, numbers, dash or underscore.");
  if (!title || title.length > DECK_LIMITS.maxTitle) throw deckProblem("INVALID_CARD_TITLE", "Card title is required (max 60 chars).");
  if (!ENDPOINT_ALLOWLIST[endpoint]) throw deckProblem("ENDPOINT_NOT_ALLOWED", "Only allow-listed Brain endpoints can back a cloud card.");
  if (!Number.isFinite(refreshSec) || refreshSec < 0 || refreshSec > DECK_LIMITS.maxRefreshSec) {
    throw deckProblem("INVALID_REFRESH", "refreshSec must be 0-86400.");
  }
  return { id, title, endpoint, refreshSec: Math.floor(refreshSec), source: "cloud" };
}

export function deckCatalog(env = process.env) {
  const cards = [...DEFAULT_CARDS];
  const raw = String(env.JARVIS_CLOUD_DECK || "").trim();
  if (raw) {
    try {
      const extra = JSON.parse(raw);
      if (Array.isArray(extra)) {
        for (const item of extra.slice(0, DECK_LIMITS.maxCards)) cards.push(validateCard(item));
      }
    } catch {
      // Bad env config never breaks the default catalog.
    }
  }
  const seen = new Set();
  return cards.filter((c) => {
    if (seen.has(c.id)) return false;
    seen.add(c.id);
    return true;
  }).slice(0, DECK_LIMITS.maxCards);
}

export function createCloudDeck({ env = process.env, store, githubAgent, capabilityEnv = env } = {}) {
  const findCard = (id) => deckCatalog(env).find((c) => c.id === String(id || "").trim().toLowerCase());

  async function payloadFor(endpoint, { deviceId } = {}) {
    switch (endpoint) {
      case "/api/founder/board":
        return founderBoard(store, { deviceId: deviceId || "deck", now: new Date() });
      case "/api/github/prs":
        return githubAgent.listPullRequests();
      case "/api/github/status":
        return githubAgent.status();
      case "/api/sandbox/status":
        return { ok: true, ...sandboxProviderStatus(env) };
      case "/api/roi/digest": {
        const { roiSummary } = await import("../harness/roi.mjs");
        const summary = await roiSummary(store, { env });
        const t = summary.today;
        return {
          ok: true,
          card: `Aaj kharch ₹${(t.spendUsd * 84).toFixed(1)} ($${t.spendUsd.toFixed(4)}) → ${t.verified}/${t.tasks} kaam done, ${t.leads} leads, ₹${(t.earnedUsd * 84).toFixed(0)} attributed ($${t.earnedUsd.toFixed(2)}).`,
          today: t, month: summary.month, routines: summary.routines,
          lowBalanceAlert: summary.arena.low || summary.arena.exhausted ? summary.arena.warning : null
        };
      }
      case "/api/arena/usage": {
        const { balanceGuard } = await import("../harness/roi.mjs");
        const settings = await store.getSettings();
        const guard = balanceGuard(env, settings.arenaUsage || {});
        return { ok: true, usage: settings.arenaUsage || {}, guard };
      }
      default:
        return { ok: false, error: "This cloud card needs to be opened through its own API endpoint.", code: "USE_DIRECT_ENDPOINT" };
    }
  }

  return {
    catalog: () => ({ ok: true, cards: deckCatalog(env), allowlist: Object.keys(ENDPOINT_ALLOWLIST), limits: DECK_LIMITS }),
    async data(id, { deviceId } = {}) {
      const card = findCard(id);
      if (!card) throw deckProblem("CARD_NOT_FOUND", "Unknown cloud card id.", 404);
      const data = await payloadFor(card.endpoint, { deviceId });
      const text = JSON.stringify(data);
      return {
        ok: true,
        card,
        payload: text.length > DECK_LIMITS.maxPayloadChars
          ? { ok: false, truncated: true, error: "Cloud card payload too large; opened endpoint directly." }
          : data
      };
    }
  };
}
