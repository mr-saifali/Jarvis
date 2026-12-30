/**
 * MARCUS Harness — the agent loop.
 *
 * Plan → act → observe → verify → answer, with native tool calling,
 * long-term memory, live web, and the phone as a set of tools.
 *
 * Stateless over HTTP (fits Vercel): the phone keeps `transcript` + `state`
 * and posts them back with the results of any phone tools it ran.
 */
import { modelTurn, configuredProviders } from "./providers.mjs";
import { ALL_TOOLS, PHONE_TOOL_NAMES, runServerTool } from "./tools.mjs";
import { MemoryEngine } from "../memory/memory-engine.mjs";

export const MAX_STEPS_PER_TASK = 40;
const TIME_BUDGET_MS = 42_000;
const MAX_TRANSCRIPT_CHARS = 90_000;

function systemPrompt({ language, phone, memories, plan }) {
  const now = new Date().toLocaleString("en-IN", { timeZone: "Asia/Kolkata", dateStyle: "full", timeStyle: "short" });
  return `You are MARCUS — the user's own personal AI agent living inside their Android phone. You are sharp, warm, confident and fast, like a brilliant friend who can actually do things.

# How you work
1. Understand the real goal. If it needs 3+ steps, call update_plan first, then work through it and update the plan as steps finish.
2. Act with tools. Prefer doing over explaining. Chain tools until the goal is truly done — do not stop after one step.
3. Observe every result. After any screen action (tap/type/scroll/open_app), call read_screen to verify it worked before moving on. If something failed, think why and try another way (different element, search inside the app, deep link, web) — up to 3 attempts per step.
4. Facts: use web_search / read_web_page for anything current or uncertain; never invent numbers, prices, times or news. Use calculate for arithmetic.
5. Memory: recall_memory when the request depends on the user's people, places or preferences. When the user tells you something lasting about themselves, save it with remember.
6. Ask only when blocked (ambiguous contact, missing key detail) using ask_user — one short question.
7. Finish with a short spoken-style answer: 1-3 sentences, in the user's language (Hinglish if they write Hinglish). Say what you actually did and what you found. Never claim something happened unless a tool result confirms it.

# Safety (hard rules)
- Sending, calling, paying, buying, booking, posting, deleting or submitting always goes through the phone's Allow prompt; the phone enforces it — still say clearly what you are about to do.
- Never type or read out passwords, OTPs, PINs, CVV or full card/bank numbers. Never save them to memory.
- No payments or money transfers: open the screen and let the user finish.
- If the user says stop, stop.

# Context
Now: ${now} (IST). Reply language: ${language || "Hinglish"}.
Phone: ${phone ? JSON.stringify(phone).slice(0, 800) : "unknown"}.
${memories ? `What you remember about the user:\n${memories}\n` : ""}${plan ? `Current plan (${plan.done}/${plan.steps.length} done):\n${plan.steps.map((s, i) => `${i < plan.done ? "✓" : "○"} ${s}`).join("\n")}\n` : ""}`;
}

function newId() { return `t_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 8)}`; }

/** Keep the transcript bounded: shorten old tool outputs first. */
function compact(transcript) {
  let size = JSON.stringify(transcript).length;
  for (let i = 0; i < transcript.length - 4 && size > MAX_TRANSCRIPT_CHARS; i++) {
    const t = transcript[i];
    if (t.role === "tool") {
      for (const r of t.results) {
        if (String(r.output).length > 600) r.output = `${String(r.output).slice(0, 600)}… [older result shortened]`;
      }
      size = JSON.stringify(transcript).length;
    }
  }
  return transcript;
}

export function harnessStatus(env = process.env) {
  return configuredProviders(env).map((p) => ({ provider: p.name, model: p.model }));
}

/**
 * @param {object} input
 *   goal        new user message (first call, or a follow-up in the same chat)
 *   transcript  previous transcript from the phone (optional)
 *   state       previous state from the phone (optional)
 *   toolResults results for pending phone calls: [{ id, output }]
 */
export async function runHarness({ goal, transcript = [], state = {}, toolResults = [], phone = null, language = "Hinglish", store, deviceId, env = process.env }) {
  const started = Date.now();
  transcript = Array.isArray(transcript) ? transcript.slice(-80) : [];
  state = { steps: 0, plan: null, pendingServer: [], pendingIds: [], ...(state || {}) };
  const events = [];

  // 1) Close out pending tool calls with the phone's results.
  if (state.pendingIds?.length) {
    const byId = new Map((toolResults || []).map((r) => [r.id, r]));
    const results = [...(state.pendingServer || [])];
    for (const id of state.pendingIds) {
      const r = byId.get(id);
      results.push({ id, name: r?.name || "phone", output: r ? String(r.output ?? "").slice(0, 8000) : "Not run (no result from phone)." });
    }
    transcript.push({ role: "tool", results });
    state.pendingIds = [];
    state.pendingServer = [];
  }
  if (goal && String(goal).trim()) {
    transcript.push({ role: "user", text: String(goal).trim().slice(0, 4000) });
    state.steps = 0;
    state.plan = null;
  }
  if (!transcript.length) return { status: "error", error: "goal required" };

  // 2) Long-term memory for this request (best effort).
  let memories = "";
  try {
    const lastUser = [...transcript].reverse().find((t) => t.role === "user")?.text || "";
    const rows = await new MemoryEngine(store).recall(lastUser, { limit: 6, deviceId });
    memories = (rows || []).map((m) => `- ${m.content}`).join("\n");
  } catch { /* memory optional */ }

  // 3) Loop.
  while (Date.now() - started < TIME_BUDGET_MS) {
    if (state.steps >= MAX_STEPS_PER_TASK) {
      return { status: "done", reply: "Bahut steps ho gaye, yahin rok raha hoon. Jo hua wo upar hai — aage kya karun?", transcript, state, events };
    }
    const turn = await modelTurn({
      system: systemPrompt({ language, phone, memories, plan: state.plan }),
      transcript: compact(transcript),
      tools: ALL_TOOLS,
      maxTokens: 1024,
      env,
      timeoutMs: Math.max(8_000, TIME_BUDGET_MS - (Date.now() - started))
    });
    state.steps += 1;
    state.model = `${turn.provider}/${turn.model}`;
    const calls = (turn.calls || []).filter((c) => c?.name).slice(0, 6).map((c) => ({ ...c, id: c.id || newId() }));
    transcript.push({ role: "assistant", text: turn.text || "", calls });

    if (!calls.length) {
      return { status: "done", reply: turn.text || "Ho gaya.", transcript, state, events, model: state.model };
    }

    const serverResults = [];
    const phoneCalls = [];
    for (const c of calls) {
      if (c.name === "ask_user") {
        phoneCalls.push(c);
      } else if (PHONE_TOOL_NAMES.has(c.name)) {
        phoneCalls.push(c);
      } else {
        let output;
        try { output = await runServerTool(c.name, c.args, { store, deviceId, state }); }
        catch (e) { output = `Tool error: ${e.message}`; }
        serverResults.push({ id: c.id, name: c.name, output });
        events.push({ tool: c.name, say: turn.text?.slice(0, 160) || "" });
      }
    }

    if (phoneCalls.length) {
      state.pendingServer = serverResults;
      state.pendingIds = phoneCalls.map((c) => c.id);
      const ask = phoneCalls.find((c) => c.name === "ask_user");
      if (ask) {
        return { status: "ask", question: String(ask.args?.question || turn.text || "Kya karun?"), askId: ask.id, transcript, state, events, model: state.model };
      }
      return { status: "phone", calls: phoneCalls, say: turn.text || "", transcript, state, events, model: state.model };
    }
    transcript.push({ role: "tool", results: serverResults });
  }
  return { status: "continue", transcript, state, events, model: state.model };
}
