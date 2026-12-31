/**
 * MARCUS Tier 1 — Data Packs (on-demand context + capability delivery).
 *
 * Instead of shipping 79 tool schemas (~33 kB) + full charter + memories +
 * phone state on EVERY turn, every prompt carries only:
 *   1) a short persona/Marcus intro,
 *   2) the catalog of pack ids + topics,
 *   3) a single tiny `fetch_packs` tool.
 *
 * The LLM requests only the packs it needs; the Brain resolves them
 * deterministically (0 Brain tokens) and unlocks exactly those tool schemas.
 * Common intents are pre-matched deterministically before the first LLM call,
 * so a basic prompt ("weather batao") needs no extra round trip.
 *
 * Controlled by JARVIS_DATA_PACKS (default true; "false" restores legacy mode).
 */
import { ALL_TOOLS } from "./tools.mjs";
import { MARCUS_CHARTER } from "../persona/saif-core.mjs";
import { githubStatus } from "../github/github-agent.mjs";
import { founderBrief } from "../founder/board.mjs";
import { listSkillManifests } from "../skills/registry.mjs";
import { MemoryEngine } from "../memory/memory-engine.mjs";
import { roiSummary, balanceGuard } from "./roi.mjs";

export const MAX_LOADED_PACKS = 6;
export const MAX_PACK_TEXT = 2_400;

/** id|topic — kept deliberately tiny (~750 bytes) for every prompt. */
export const PACK_CATALOG = Object.freeze([
  { id: "persona", topic: "identity,loyalty,safety", tools: [] },
  { id: "profile", topic: "Saif prefs,timezone", tools: [] },
  { id: "device", topic: "phone state,permissions", tools: [] },
  { id: "memory", topic: "facts,people,places", tools: ["remember", "recall_memory"] },
  { id: "projects", topic: "goals,tasks,Diemenu", tools: [] },
  { id: "github", topic: "repo,PRs,CI", tools: ["github_status", "github_push", "github_pr", "github_merge"] },
  { id: "browser", topic: "tabs,tasks,panes", tools: ["browser_research", "browser_windows", "browser_workflow"] },
  { id: "browser_core", topic: "navigate,DOM,click,fill", tools: ["browser_navigate", "browser_wait", "browser_read_dom", "browser_click", "browser_fill", "browser_press", "browser_select", "browser_check", "browser_hover", "browser_scroll", "browser_page_text", "browser_find", "browser_extract", "browser_back", "browser_forward", "browser_reload", "browser_tabs", "browser_show", "browser_hide"] },
  { id: "browser_adv", topic: "checkpoint,handoff,visual", tools: ["browser_inspect", "browser_tasks", "browser_checkpoint", "browser_visual", "browser_handoff"] },
  { id: "founder", topic: "board,captures,priorities", tools: ["founder_capture", "founder_board", "founder_done"] },
  { id: "skills", topic: "routines,skills,0-token wins", tools: ["update_plan"] },
  { id: "roi", topic: "spend,balance,ROI", tools: [] },
  { id: "web_quick", topic: "weather,time,math,translate", tools: ["weather", "current_time", "calculate", "translate", "convert_unit"] },
  { id: "web_search", topic: "search,news,wiki,stocks", tools: ["web_search", "read_web_page", "news", "wikipedia", "youtube_transcript", "stock_price", "convert_currency"] },
  { id: "phone_basic", topic: "apps,screen,tap,location", tools: ["phone_action", "open_app", "open_url", "read_screen", "tap", "type_text", "scroll", "navigate", "wait", "get_location", "find_nearby", "screen_recall", "screen_time", "expenses", "phone_health", "auto_reply"] },
  { id: "phone_comm", topic: "SMS,WhatsApp,calls,mail", tools: ["call_contact", "send_sms", "send_whatsapp", "schedule_message", "read_notifications", "reply_notification", "gmail_read", "gmail_send"] },
  { id: "dev", topic: "code,sandbox", tools: ["code_search", "dev_sandbox"] },
  { id: "deck", topic: "cloud cards", tools: ["deck_list", "deck_add", "deck_refresh"] },
  { id: "ask", topic: "one question", tools: ["ask_user"] }
]);

export const PACK_BY_ID = new Map(PACK_CATALOG.map((p) => [p.id, p]));
const TOOL_BY_NAME = new Map(ALL_TOOLS.map((t) => [t.name, t]));

export const FETCH_PACKS_TOOL = Object.freeze({
  name: "fetch_packs",
  description: "Load needed catalog packs by comma-separated id; unlocks their data and tools.",
  parameters: {
    type: "object",
    properties: { packs: { type: "string", description: "Comma-separated pack ids, e.g. web_quick, memory" } },
    required: ["packs"]
  }
});

export const PACK_INTRO = `# Who you are
You are MARCUS — Saif's personal OS, for life. Candid, evidence over assumptions; Saif stays in control. Never invent facts or claim actions without tool proof. No OTP/passwords/cards; sends/payments/merges need phone Allow.

# Data packs
Call fetch_packs with needed catalog ids to unlock their data and tools. Never guess unlocked data.`;

export function packMenu(loaded = []) {
  const has = new Set(loaded);
  return `# Available data packs (id:topic)\n${PACK_CATALOG.map((p) =>
    `${p.id}:${p.topic}${has.has(p.id) ? " [loaded]" : ""}`).join("\n")}`;
}

/**
 * Byte-stable static prefix — NO timestamp or per-turn values in the system
 * prompt, so Arena / Anthropic / OpenAI prompt caches can hit on every turn.
 * Dynamic IST clock travels in a trailing user line instead (see runHarness).
 */
export function packSystem({ language, loaded = [] } = {}) {
  return `${PACK_INTRO}\n\n${packMenu(loaded)}\n\n# Context\nReply language: ${language || "Hinglish"}.`;
}

export function activeToolsFor(loaded = []) {
  const names = new Set(["fetch_packs"]);
  for (const id of loaded) for (const n of (PACK_BY_ID.get(id)?.tools || [])) names.add(n);
  return [FETCH_PACKS_TOOL, ...[...names].filter((n) => n !== "fetch_packs").map((n) => TOOL_BY_NAME.get(n)).filter(Boolean)];
}

/** Deterministic pre-match: common goals load the right pack on turn 1 (0 tokens). */
export function deterministicPackHints(goal = "") {
  const g = String(goal || "").toLowerCase();
  const hits = [];
  const add = (id, re) => { if (re.test(g) && !hits.includes(id)) hits.push(id); };
  add("web_quick", /\b(weather|mausam|time|baje|kitne baje|calculate|math|solve|translate|convert|degree|temp)\b/);
  add("web_search", /\b(search|google|news|khabar|wikipedia|stock|share|price|youtube|video|latest|kya hai|kitna hai)\b/);
  add("memory", /\b(yaad|remember|memory|recall|mujhe pata|mere baare|kotlin|saif)\b/);
  add("projects", /\b(project|goal|diemenu|restaurant|task|plan|idea|park|commit)\b/);
  add("github", /\b(github|pr|pull request|merge|commit|branch|repo|code push)\b/);
  add("browser", /\b(browser|website|site|tab|pane|multi.?screen|window|web app|form)\b/);
  add("founder", /\b(founder|board|capture|priority|priorities|shipped)\b/);
  add("roi", /\b(kharch|spend|balance|budget|roi|tokens|usage|kitna laga|paisa|billing)\b/);
  add("phone_basic", /\b(open app|khol|screen|tap|click|location|battery|phone|dnd|brightness)\b/);
  add("phone_comm", /\b(message|sms|whatsapp|call|notification|gmail|email|mail)\b/);
  add("dev", /\b(sandbox|terminal|shell|code search|build)\b/);
  add("deck", /\b(deck|card|widget)\b/);
  add("skills", /\b(routine|skill|win|0.?token|repeat)\b/);
  add("persona", /\b(who are you|tum kaun|apna intro|rules|identity)\b/);
  add("ask", /\b(kya|kaunsa|confirm|puchho|ask)\b/);
  return hits.slice(0, 2);
}

const clip = (s, n = MAX_PACK_TEXT) => {
  const t = String(s ?? "").trim();
  return t.length > n ? `${t.slice(0, n)}… [pack trimmed]` : t;
};

/** Resolve one pack deterministically — 0 Brain tokens, bounded output. */
export async function resolvePack(id, { store, env = process.env, phone = null, goal = "", deviceId = "auto" } = {}) {
  const def = PACK_BY_ID.get(id);
  if (!def) return null;
  const settings = store?.getSettings ? await store.getSettings().catch(() => ({})) : {};
  let data = "";
  try {
    switch (id) {
      case "persona": data = MARCUS_CHARTER; break;
      case "profile": data = JSON.stringify({
        timezone: settings.timezone || "Asia/Kolkata",
        language: settings.language || "Hinglish",
        confirmSensitiveActions: settings.confirm_sensitive_actions ?? true
      }); break;
      case "device": data = JSON.stringify({ phone: phone || {}, deviceId }); break;
      case "memory": {
        const rows = await new MemoryEngine(store).recall(goal || "Saif", { limit: 6 }).catch(() => []);
        data = rows?.length ? rows.map((m) => `- ${m.content}`).join("\n") : "No stored memories matched this goal.";
        break;
      }
      case "projects": {
        const goals = await store?.listGoals?.().catch(() => []) || [];
        const tasks = await store?.listTasks?.().catch(() => []) || [];
        data = JSON.stringify({
          goals: goals.slice(0, 6).map((g) => ({ title: g.title, status: g.status })),
          tasks: tasks.slice(0, 6).map((t) => ({ text: t.text || t.title, status: t.status })),
          diemenuNote: "Diemenu = Saif's restaurant-tech product (real customers, real operations)."
        });
        break;
      }
      case "github": data = JSON.stringify({ ...githubStatus(env), tools: def.tools }); break;
      case "browser": data = JSON.stringify({
        browserOpen: phone?.browser_open || false,
        tabs: phone?.browser_tabs || 0,
        activeTasks: phone?.browser_tasks_active || 0,
        handoffPending: phone?.browser_handoff_pending || "",
        hint: "Use browser_research for 0-token multi-site briefs; browser_windows for up to 6 panes."
      }); break;
      case "founder": data = JSON.stringify((await founderBrief(store, { deviceId }).catch(() => ({ text: "Founder board unavailable." })))); break;
      case "skills": data = JSON.stringify({
        manifests: listSkillManifests().slice(0, 8).map((s) => s.name || s.id),
        savedRoutines: (settings.routines || []).slice(0, 8).map((r) => r.name),
        zeroTokenWins: (settings.winRoutines || []).slice(0, 8).map((r) => r.name)
      }); break;
      case "roi": {
        const summary = await roiSummary(store, { env }).catch(() => null);
        data = summary ? JSON.stringify({
          today: summary.today, routines: summary.routines, arena: summary.arena,
          note: "Arena balance is an estimate from reported response tokens."
        }) : "ROI ledger unavailable.";
        break;
      }
      case "web_quick": data = "Quick utilities loaded: weather (default Patna), current_time (IST), calculate, translate, convert_unit."; break;
      case "web_search": data = "Web/news/wiki/stock/currency tools loaded. Never invent prices or news."; break;
      case "phone_basic": data = "Phone screen/app/location tools loaded. Read screen after every action."; break;
      case "phone_comm": data = "Messaging/call/notification/Gmail tools loaded. All sends go through phone Allow."; break;
      case "dev": data = "code_search (read-only) + dev_sandbox (Allow-gated) loaded. Never claim a command ran without real output."; break;
      case "deck": data = "Cloud Deck tools loaded (allow-listed endpoints only)."; break;
      case "ask": data = "ask_user available — one short question, ends this run."; break;
      default: data = "";
    }
  } catch {
    data = `${def.topic} — data temporarily unavailable.`;
  }
  return { id, text: clip(data), tools: def.tools };
}

export async function resolvePacks(ids, opts = {}) {
  const clean = [...new Set(Array.isArray(ids) ? ids : String(ids || "").split(/[\s,]+/))]
    .map((s) => String(s || "").trim().toLowerCase()).filter(Boolean);
  const valid = clean.filter((id) => PACK_BY_ID.has(id));
  const unknown = clean.filter((id) => !PACK_BY_ID.has(id));
  const loaded = [...new Set([...(opts.loaded || []), ...valid])].slice(0, MAX_LOADED_PACKS);
  const packs = [];
  for (const id of valid.slice(0, MAX_LOADED_PACKS)) {
    const p = await resolvePack(id, opts);
    if (p) packs.push(p);
  }
  return { loaded, packs, unknown };
}
