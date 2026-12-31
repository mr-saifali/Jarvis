/**
 * MARCUS Tier 1 — Outcome / ROI ledger, Arena balance guard and
 * "win → 0-token routine" promotion.
 *
 * Deterministic, 0 Brain tokens. Everything is stored in the existing settings
 * row (settings.roiRows, settings.winRoutines, settings.arenaUsage), so both
 * LocalJsonStore and SupabaseRestStore work with zero DB migrations.
 *
 * Honesty contract: Arena publishes no balance/billing REST API, so balance
 * remaining here is an accounting estimate built from real per-response token
 * usage + known prices. The phone still points Saif to platform.arena.ai → Billing.
 */
import { estimatedCostUsd } from "../llm/spending-guard.mjs";
import { toolEvidence } from "./verify.mjs";

export const ROI_OUTCOMES = new Set(["none", "saved", "lead", "earned", "client", "content", "shipped"]);
export const MAX_ROI_ROWS = 80;
export const MAX_WIN_ROUTINES = 40;

// Only reversible/read/open/remember tools may be distilled into a 0-token
// replay routine. Never send, pay, submit, delete or type into a form.
export const SAFE_ROUTINE_TOOLS = new Set([
  "open_app", "open_url", "navigate", "browser_navigate", "browser_back",
  "browser_forward", "browser_reload", "browser_read_dom", "browser_page_text",
  "browser_find", "browser_extract", "browser_tabs", "browser_research",
  "browser_windows", "web_search", "read_web_page", "remember", "flashlight",
  "brightness", "volume", "dnd", "weather", "news", "math", "translate",
  "define", "wikipedia", "rss", "youtube_transcript", "stock_price", "deck_list"
]);

const STOP_WORDS = new Set([
  "the", "a", "an", "and", "or", "to", "for", "of", "in", "on", "at", "by",
  "se", "ka", "ki", "ke", "ko", "me", "par", "aur", "ya", "karo", "karna",
  "mujhe", "mere", "mera", "batao", "dikhao", "kholo", "khol", "do", "hai",
  "how", "what", "please", "can", "you", "my", "is", "are", "with"
]);

export function normalizeOutcome(raw) {
  const v = String(raw || "none").trim().toLowerCase();
  if (ROI_OUTCOMES.has(v)) return v;
  if (/^\$?\d/.test(v)) return "earned";
  return "none";
}

export function keywordsOf(text) {
  return [...new Set(String(text || "").toLowerCase()
    .replace(/[^a-z0-9\u0900-\u097f ]+/g, " ")
    .split(/\s+/)
    .filter((w) => w.length >= 3 && !STOP_WORDS.has(w)))].slice(0, 24);
}

export function estimateRunUsage(model = "arena-auto", usage = {}) {
  const input = Number(usage.input || usage.inputTokens || usage.prompt_tokens || 0);
  const output = Number(usage.output || usage.outputTokens || usage.completion_tokens || 0);
  const cacheRead = Number(usage.cacheRead || usage.cache_read_input_tokens || 0);
  const bare = String(model || "arena-auto").replace(/^[^/]+\//, "");
  // Providers report prompt_tokens inclusive of cached_tokens; avoid double
  // charging the cached part by pricing only the non-cached input at full rate.
  const billableInput = Math.max(0, input - cacheRead);
  return {
    input, output, cacheRead,
    total: input + output,
    usd: estimatedCostUsd(bare, { input: billableInput, output, cacheRead })
  };
}

export function balanceGuard(env = process.env, totals = {}) {
  const autoBudget = Math.max(0, Number(env.ARENA_AUTO_BUDGET_USD ?? 48) || 0);
  const directBudget = Math.max(0, Number(env.ARENA_DIRECT_BUDGET_USD ?? 15) || 0);
  const lowThreshold = Math.max(0, Number(env.ARENA_LOW_BALANCE_USD ?? 5) || 0);
  const autoUsd = Number(totals.autoUsd || 0);
  const directUsd = Number(totals.directUsd || 0);
  const autoRemaining = Math.max(0, autoBudget - autoUsd);
  const directRemaining = Math.max(0, directBudget - directUsd);
  const exhausted = (autoBudget > 0 && autoRemaining <= 0) || (directBudget > 0 && directRemaining <= 0);
  const low = exhausted || (lowThreshold > 0 &&
    ((autoBudget > 0 && autoRemaining <= lowThreshold) || (directBudget > 0 && directRemaining <= lowThreshold)));
  return {
    ok: !exhausted,
    low,
    exhausted,
    autoBudgetUsd: autoBudget,
    directBudgetUsd: directBudget,
    autoSpentUsd: Number(autoUsd.toFixed(4)),
    directSpentUsd: Number(directUsd.toFixed(4)),
    autoRemainingUsd: Number(autoRemaining.toFixed(4)),
    directRemainingUsd: Number(directRemaining.toFixed(4)),
    warning: exhausted
      ? "Arena estimated balance exhausted — paid calls band kar diye, platform.arena.ai → Billing check karo."
      : low
        ? "Arena estimated balance kam ho raha hai — platform.arena.ai → Billing par top-up karo."
        : "",
    note: "Estimate from reported response tokens + local price table; Arena has no balance REST API."
  };
}

/** Accumulate real per-response token usage into two buckets: auto ($48) and direct ($15). */
export async function recordModelUsage(store, { provider = "", model = "unknown", usage = {}, env = process.env, at = Date.now() } = {}) {
  if (!store || provider !== "arena") return null;
  const settings = await store.getSettings();
  const totals = { ...(settings.arenaUsage || {}) };
  const est = estimateRunUsage(model, usage);
  const bucket = String(model || "").trim() === String(env.ARENA_MODEL || "arena-auto").trim() ? "auto" : "direct";
  totals.autoUsd = Number(totals.autoUsd || 0) + (bucket === "auto" ? est.usd : 0);
  totals.directUsd = Number(totals.directUsd || 0) + (bucket === "direct" ? est.usd : 0);
  totals.autoTokens = Number(totals.autoTokens || 0) + (bucket === "auto" ? est.total : 0);
  totals.directTokens = Number(totals.directTokens || 0) + (bucket === "direct" ? est.total : 0);
  totals.calls = Number(totals.calls || 0) + 1;
  totals.cacheReadTokens = Number(totals.cacheReadTokens || 0) + est.cacheRead;
  if (est.cacheRead > 0) totals.cachedCalls = Number(totals.cachedCalls || 0) + 1;
  totals.updatedAt = new Date(at).toISOString();
  await store.updateSettings({ arenaUsage: totals });
  return { bucket, ...est, guard: balanceGuard(env, totals) };
}

export function promoteWinRoutine(winRoutines, { goal, transcript = [], verification, outcome, usd = 0 }) {
  if (!verification?.ok) return null;
  if (outcome === "none") return null;
  const evidence = toolEvidence(transcript).filter((e) => e.ok && SAFE_ROUTINE_TOOLS.has(e.name));
  if (evidence.length < 1) return null;
  const cleanGoal = String(goal || "").trim().slice(0, 140);
  const keywords = keywordsOf(cleanGoal);
  if (keywords.length < 2) return null;
  const steps = evidence.slice(0, 6).map((e) => ({ tool: e.name, args: {} }));
  const name = cleanGoal.slice(0, 48).toLowerCase();
  const rest = (winRoutines || []).filter((r) => r.name !== name);
  const routine = {
    id: `win_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 6)}`,
    name,
    goal: cleanGoal,
    keywords,
    outcome,
    steps,
    savedUsdEstimate: Number(usd.toFixed(4)),
    uses: 0,
    createdAt: new Date().toISOString()
  };
  return [routine, ...rest].slice(0, MAX_WIN_ROUTINES);
}

export function matchWinRoutine(winRoutines = [], goal = "") {
  const keys = keywordsOf(goal);
  if (!keys.length) return null;
  let best = null;
  let score = 0;
  for (const r of winRoutines) {
    const overlap = keys.filter((k) => (r.keywords || []).includes(k)).length;
    if (overlap >= 2 && overlap > score) { best = r; score = overlap; }
  }
  return best;
}

export function replayWinRoutine(winRoutines = [], goal = "") {
  const hit = matchWinRoutine(winRoutines, goal);
  if (!hit) return null;
  return {
    ok: true,
    replayed: true,
    tokensUsed: 0,
    brainTokens: 0,
    routineId: hit.id,
    name: hit.name,
    outcome: hit.outcome,
    actions: hit.steps.map((s) => ({ tool: s.tool, args: s.args })),
    note: "0 Brain tokens · previously verified winning steps, safe read/open/remember only."
  };
}

/** Outcome per model run + optional deterministic routine promotion. */
export async function recordRunOutcome(store, {
  deviceId = "auto",
  goal = "",
  model = "arena/arena-auto",
  usage = {},
  verification = {},
  transcript = [],
  state = {},
  outcome = "none",
  earnedUsd = 0,
  savedUsd = 0,
  leads = 0,
  env = process.env,
  at = Date.now()
} = {}) {
  if (!store) return null;
  const settings = await store.getSettings();
  const est = estimateRunUsage(model, usage);
  const cleanOutcome = normalizeOutcome(outcome);
  const money = Number(earnedUsd) > 0 ? Number(earnedUsd) : (cleanOutcome === "earned" ? Number(savedUsd) || 0 : 0);
  const row = {
    id: `roi_${at.toString(36)}_${Math.random().toString(36).slice(2, 6)}`,
    deviceId: String(deviceId || "auto").slice(0, 80),
    goal: String(goal || "").trim().slice(0, 200),
    model,
    outcome: cleanOutcome,
    verified: verification.ok === true,
    issues: Array.isArray(verification.issues) ? verification.issues.slice(0, 8) : [],
    tools: [...new Set(toolEvidence(transcript).filter((e) => e.ok).map((e) => e.name))].slice(0, 20),
    calls: Array.isArray(state?.events) ? state.events.length : 0,
    tokens: est.total,
    usd: Number(est.usd.toFixed(5)),
    earnedUsd: Number(money) || 0,
    savedUsd: Number(savedUsd) || 0,
    leads: Math.max(0, Math.floor(Number(leads) || 0)),
    at: new Date(at).toISOString()
  };
  const rows = [row, ...(settings.roiRows || [])].slice(0, MAX_ROI_ROWS);
  const routines = promoteWinRoutine(settings.winRoutines || [], {
    goal: row.goal, transcript, verification, outcome: cleanOutcome, usd: row.usd
  });
  const patch = { roiRows: rows };
  if (routines) patch.winRoutines = routines;
  await store.updateSettings(patch);
  return { row, routine: routines?.[0] || null };
}

export async function roiSummary(store, { env = process.env, now = Date.now() } = {}) {
  const settings = await store.getSettings();
  const rows = settings.roiRows || [];
  const routines = settings.winRoutines || [];
  const dayStart = new Date(now).setUTCHours(0, 0, 0, 0);
  const monthStart = new Date(now);
  monthStart.setUTCDate(1);
  monthStart.setUTCHours(0, 0, 0, 0);
  const inWindow = (r, since) => Date.parse(r.at || 0) >= since;
  const summarize = (list) => ({
    tasks: list.length,
    verified: list.filter((r) => r.verified).length,
    spendUsd: Number(list.reduce((s, r) => s + Number(r.usd || 0), 0).toFixed(4)),
    tokens: list.reduce((s, r) => s + Number(r.tokens || 0), 0),
    earnedUsd: Number(list.reduce((s, r) => s + Number(r.earnedUsd || 0), 0).toFixed(4)),
    savedUsd: Number(list.reduce((s, r) => s + Number(r.savedUsd || 0), 0).toFixed(4)),
    leads: list.reduce((s, r) => s + Number(r.leads || 0), 0),
    outcomes: list.reduce((acc, r) => { acc[r.outcome] = (acc[r.outcome] || 0) + 1; return acc; }, {})
  });
  const today = summarize(rows.filter((r) => inWindow(r, dayStart)));
  const month = summarize(rows.filter((r) => inWindow(r, monthStart)));
  const arena = balanceGuard(env, settings.arenaUsage || {});
  return {
    ok: true,
    today,
    month,
    all: summarize(rows),
    routines: routines.length,
    zeroTokenReady: routines.map((r) => ({ id: r.id, name: r.name, outcome: r.outcome, steps: r.steps.length })),
    recent: rows.slice(0, 12),
    arena
  };
}
