/**
 * MARCUS Solo Founder / Developer Command Center.
 *
 * Deterministic quick-capture, follow-up board, and daily brief — works with
 * zero API keys or model calls. Captures spoken/typed thoughts ("todo: ...",
 * "followup: Ravi ko quote bhejna kal shaam 6", "bug: checkout 500",
 * "idea: ...") into a structured board with due times, ranking and honest
 * completion tracking. Everything is stored on the user's own Brain.
 */
import { makeId } from "../store.mjs";

export const CAPTURE_TYPES = ["todo", "followup", "idea", "bug", "decision", "lead", "invoice", "meeting", "note"];

const PREFIX_MAP = {
  todo: "todo", task: "todo", "to-do": "todo", kaam: "todo",
  followup: "followup", "follow-up": "followup", "follow up": "followup", "follow up:": "followup",
  idea: "idea", "naya idea": "idea",
  bug: "bug", "bug log": "bug", issue: "bug",
  decision: "decision", "decision log": "decision",
  lead: "lead", client: "lead",
  invoice: "invoice", bill: "invoice", payment: "invoice",
  meeting: "meeting", call: "meeting",
  note: "note", "yaad dilana": "todo", "yaad rakh": "note"
};
const PREFIX_RE = new RegExp(`^(${Object.keys(PREFIX_MAP).sort((a, b) => b.length - a.length).map((s) => s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")).join("|")})\\s*[:\\-]\\s*(.+)$`, "i");

const IST_DAY = (now = new Date()) => now.toLocaleDateString("en-CA", { timeZone: "Asia/Kolkata" });

function parseDue(text, now = new Date()) {
  const p = text.toLowerCase();
  let days = 0;
  let hour = null;
  let minute = 0;
  let matched = false;

  const rel = p.match(/\bin\s+(\d+)\s*(?:min(?:ute)?s?|ghante?|hours?|hrs?)\b|\b(\d+)\s*(?:min(?:ute)?s?|minat|ghante?|ghanta|hours?|hrs?)\s*(?:baad|me|mein|later)?\b/);
  if (rel) {
    const n = Number(rel[1] || rel[2]);
    if (n > 0 && n <= 720) {
      const unit = (rel[1] ? (p.includes("min") ? "min" : "hour") : (/min|minat/.test(rel[0]) ? "min" : "hour"));
      return new Date(now.getTime() + n * (unit === "min" ? 60_000 : 3_600_000)).toISOString();
    }
  }
  const dayRel = p.match(/\b(\d+)\s*(?:din|day)s?\s*(?:baad|me|mein|later)\b|\bnext\s+week\b|\bparso\b|\bkal\b|\baaj\b|\btoday\b|\btomorrow\b/);
  if (dayRel) {
    const t = dayRel[0];
    if (/\bnext\s+week\b/.test(t)) days = 7;
    else if (/\bparso\b/.test(t)) days = 2;
    else if (/\bkal\b|\btomorrow\b/.test(t)) days = 1;
    else if (/\b(\d+)\s*(?:din|day)s?\b/.test(t)) days = Math.min(30, Number(t.match(/\d+/)[0]));
    matched = true;
  }
  const time = p.match(/\b(subah|savere|dopahar|dophar|shaam|sham|raat|morning|afternoon|evening|night)?\s*(\d{1,2})(?:[:.](\d{2}))?\s*(?:baje|bje|o'?clock|am|pm)\b/);
  if (time) {
    hour = Number(time[2]);
    minute = Number(time[3] || 0);
    if (hour > 23 || minute > 59) return null;
    const pm = /\b(pm|shaam|sham|raat|evening|night|dopahar|dophar|afternoon)\b/.test(time[0]);
    const am = /\b(am|subah|savere|morning)\b/.test(time[0]);
    if (pm && hour >= 1 && hour <= 11) hour += 12;
    if (/\b(raat|night)\b/.test(time[0]) && hour === 12) hour = 0;
    if (am && hour === 12) hour = 0;
    matched = true;
  }
  if (!matched) return null;
  // Build in IST (UTC+05:30) without external tz libraries.
  const istNow = new Date(now.getTime() + 5.5 * 3_600_000);
  istNow.setUTCDate(istNow.getUTCDate() + days);
  if (hour == null) {
    istNow.setUTCHours(18, 0, 0, 0); // "kal" alone defaults to 6 PM IST.
  } else {
    istNow.setUTCHours(hour, minute, 0, 0);
    if (days === 0 && istNow.getTime() <= now.getTime() + 5.5 * 3_600_000) istNow.setUTCDate(istNow.getUTCDate() + 1);
  }
  return new Date(istNow.getTime() - 5.5 * 3_600_000).toISOString();
}

/** Parse a quick-capture line into { type, text, dueAt, person, tags }. */
export function parseCapture(raw, now = new Date()) {
  const input = String(raw || "").trim().slice(0, 2000);
  const m = input.match(PREFIX_RE);
  const type = m ? PREFIX_MAP[m[1].toLowerCase()] : "note";
  let body = (m ? m[2] : input).trim();
  if (!body) return null;
  const dueAt = parseDue(body, now);
  if (dueAt) {
    // Keep the text readable; do not silently alter the user's wording.
    // (Due time is displayed separately and used for ranking.)
  }
  const person = body.match(/\b(?:([A-Za-z][A-Za-z .'-]{1,28})\s+ko\b|\bto\s+([A-Za-z][A-Za-z .'-]{1,28}))/i);
  const tags = [...body.matchAll(/#([\p{L}\p{N}_-]{2,24})/gu)].map((x) => x[1].slice(0, 24)).slice(0, 6);
  return { type, text: body.slice(0, 1200), dueAt, person: (person?.[1] || person?.[2] || "").trim(), tags };
}

export async function addCapture(store, { text, type, deviceId = "auto", now = new Date() } = {}) {
  const parsed = parseCapture(text, now);
  if (!parsed) throw Object.assign(new Error("Capture text is empty"), { status: 400 });
  return store.createCapture({
    id: makeId("cap"),
    device_id: String(deviceId || "auto").slice(0, 80),
    type: type && CAPTURE_TYPES.includes(String(type).toLowerCase()) ? String(type).toLowerCase() : parsed.type,
    text: parsed.text,
    status: "open",
    due_at: parsed.dueAt,
    person: parsed.person,
    tags: parsed.tags,
    meta: {},
    completed_at: null
  });
}

export async function completeCapture(store, { id, text, deviceId = "auto", now = new Date() } = {}) {
  let item = id ? await store.getCapture(String(id)) : null;
  if (!item && text) {
    const q = String(text).trim().toLowerCase().slice(0, 120);
    const rows = await store.listCaptures(200, deviceId);
    item = rows.find((r) => r.status === "open" && (r.text || "").toLowerCase().includes(q));
  }
  if (!item) return null;
  if (item.status === "done") return item;
  return store.updateCapture(item.id, { status: "done", completed_at: now.toISOString() });
}

/** Structured founder board with overdue / today / upcoming / backlog buckets. */
export async function founderBoard(store, { deviceId = "auto", filter = "all", now = new Date() } = {}) {
  const rows = await store.listCaptures(200, deviceId);
  const today = IST_DAY(now);
  const open = rows.filter((r) => r.status !== "done");
  const dueOf = (r) => (r.due_at ? new Date(r.due_at).getTime() : Infinity);
  const overdue = open.filter((r) => dueOf(r) < now.getTime()).sort((a, b) => dueOf(a) - dueOf(b));
  const dueToday = open.filter((r) => r.due_at && dueOf(r) >= now.getTime() && new Date(r.due_at).toLocaleDateString("en-CA", { timeZone: "Asia/Kolkata" }) === today).sort((a, b) => dueOf(a) - dueOf(b));
  const upcoming = open.filter((r) => r.due_at && dueOf(r) >= now.getTime() && !dueToday.includes(r)).sort((a, b) => dueOf(a) - dueOf(b));
  const backlog = open.filter((r) => !r.due_at).sort((a, b) => new Date(b.created_at) - new Date(a.created_at));
  const doneToday = rows.filter((r) => r.status === "done" && r.completed_at && new Date(r.completed_at).toLocaleDateString("en-CA", { timeZone: "Asia/Kolkata" }) === today);
  const priority = { followup: 0, invoice: 1, todo: 2, bug: 3, meeting: 4, lead: 5, decision: 6, idea: 7, note: 8 };
  const top3 = [...overdue, ...dueToday, ...backlog, ...upcoming]
    .slice(0, 20)
    .sort((a, b) => (priority[a.type] ?? 9) - (priority[b.type] ?? 9))
    .slice(0, 3);
  const filtered = filter === "all" ? open : open.filter((r) => r.type === filter);
  return { overdue, dueToday, upcoming, backlog, doneToday, top3, openCount: open.length, filtered };
}

/** Deterministic Hinglish founder brief — no model or API key required. */
export async function founderBrief(store, { deviceId = "auto", mode = "today", now = new Date() } = {}) {
  const board = await founderBoard(store, { deviceId, now });
  const lines = [];
  const title = mode === "wrap" ? "Shaam ka review" : "Aaj ka Founder Brief";
  lines.push(`${title}, ${board.openCount} open item${board.openCount === 1 ? "" : "s"}.`);

  if (board.overdue.length) {
    lines.push(`OVERDUE (${board.overdue.length}): ${board.overdue.slice(0, 5).map((r) => `[${r.type}] ${r.text}`).join(" | ")}`);
  }
  if (board.dueToday.length) {
    lines.push(`Aaj due (${board.dueToday.length}): ${board.dueToday.slice(0, 5).map((r) => `[${r.type}] ${r.text}`).join(" | ")}`);
  }
  if (board.backlog.length) {
    lines.push(`Bina due ke (${board.backlog.length}): ${board.backlog.slice(0, 4).map((r) => `[${r.type}] ${r.text}`).join(" | ")}`);
  }
  if (board.doneToday.length) {
    lines.push(`Aaj complete: ${board.doneToday.length} item${board.doneToday.length === 1 ? "" : "s"}.`);
  }

  let runs = [];
  try { runs = await store.listAgentRuns(10, deviceId); } catch { /* optional */ }
  const activeRuns = (runs || []).filter((r) => r.status === "active" || r.status === "waiting_phone" || r.status === "waiting_user");
  if (activeRuns.length) {
    lines.push(`Active agent goals (${activeRuns.length}): ${activeRuns.slice(0, 3).map((r) => `${r.title} [${r.status}]`).join(" | ")}`);
  }
  let goals = [];
  try { goals = await store.listGoals(); } catch { /* optional */ }
  const openGoals = (goals || []).filter((g) => g.status === "active");
  if (openGoals.length) lines.push(`Long-term goals: ${openGoals.slice(0, 3).map((g) => g.title).join(" | ")}`);

  let spending = null;
  try {
    const { getSpendingGuard } = await import("../llm/spending-guard.mjs");
    spending = await getSpendingGuard().status();
  } catch { /* optional */ }
  if (spending?.enabled) lines.push(`Remote model budget: ${spending.usd?.day ?? "?"} USD aaj tak.`);

  if (board.top3.length) {
    lines.push("Top 3 next actions: " + board.top3.map((r, i) => `${i + 1}) [${r.type}] ${r.text}`).join("  "));
  } else {
    lines.push("Sab kuch clear hai — naya kaam capture karo: 'todo: ...' ya 'followup: ...'.");
  }
  return {
    ok: true,
    mode,
    text: lines.join("\n"),
    counts: {
      open: board.openCount,
      overdue: board.overdue.length,
      dueToday: board.dueToday.length,
      doneToday: board.doneToday.length,
      activeRuns: activeRuns.length
    },
    top3: board.top3
  };
}
