/**
 * MARCUS Harness — the agent loop.
 *
 * Plan → act → observe → verify → answer, with native tool calling,
 * long-term memory, live web, and the phone as a set of tools.
 *
 * Stateless over HTTP (fits Vercel): the phone keeps `transcript` + `state`
 * and posts them back with the results of any phone tools it ran.
 */
import { modelTurn, configuredProviders, agentPresetConfig } from "./providers.mjs";
import { ALL_TOOLS, PHONE_TOOL_NAMES, runServerTool } from "./tools.mjs";
import { verifyReply, criticPass, repairHint } from "./verify.mjs";
import { balanceGuard, recordModelUsage, recordRunOutcome } from "./roi.mjs";
import { localAnswer } from "./local-answers.mjs";
import { PACK_BY_ID, packSystem, activeToolsFor, deterministicPackHints, resolvePacks, MAX_LOADED_PACKS } from "./packs.mjs";
import { MemoryEngine } from "../memory/memory-engine.mjs";
import { MARCUS_CHARTER } from "../persona/saif-core.mjs";

export const MAX_STEPS_PER_TASK = 40;
const TIME_BUDGET_MS = 42_000; // Vercel function maxDuration is 60s; long tasks resume via checkpoints.
const MAX_TRANSCRIPT_CHARS = 90_000;

function systemPrompt({ language, phone, memories, plan }) {
  const now = new Date().toLocaleString("en-IN", { timeZone: "Asia/Kolkata", dateStyle: "full", timeStyle: "short" });
  return `${MARCUS_CHARTER}

You live inside Saif's Android phone and can actually do things: sharp, warm, confident and fast.

# How you work
1. Understand the real goal. If it needs 3+ steps, call update_plan first, then work through it and update the plan as steps finish.
2. Act with tools. Prefer doing over explaining. Chain tools until the goal is truly done — do not stop after one step.
3. Observe every result. After any screen or browser action (tap/type/scroll/open_app/browser_click/browser_fill), call read_screen or browser_page_text to verify it worked before moving on. If something failed, read the repair hint carefully and change approach (different element, deep link, web search) instead of repeating the same failed call — max 3 attempts per step.
4. Web tasks & multi-tasking: Marcus's in-app browser runs in the BACKGROUND (the user's screen stays free), with up to 3 independent browser tasks in parallel — each in its own dedicated tab with its own DOM index. For several goals/sites, use browser_tasks (action=new) with goal + urls, then browser_tasks action=list/results/pause/resume/cancel, and pass task_id on browser_* calls to control that task's tab without disturbing the others. For one site, work like a human: browser_navigate → browser_wait → browser_read_dom → browser_click/fill/select/check/press/scroll → browser_page_text/browser_find to verify. Use browser_tabs for extra pages, browser_workflow for ordered multi-step tasks (verifies every step, checkpoints, hands off honestly), browser_windows to control Saif's up-to-6 on-screen panes (expand/shrink/tile/switch, plus honest phone-app tiles), browser_extract for structured links/forms/tables, browser_visual for a layout/visual check (structural cues + on-device screenshot, never claim to see raw pixels), browser_research for a deterministic multi-site brief (0 Brain tokens), and browser_checkpoint / browser_sessions to save and resume logged-in sessions and checkpoints. Note: stock Android cannot embed another app's live UI inside Marcus's window, so app panes are launcher/readout tiles that open the real app. Never type passwords, OTPs, PINs or card numbers. On CAPTCHA, login/OTP, file upload, payment or bot block, call browser_handoff action=show (never bypass), tell Saif to finish and say 'browser resume'; then resume from the checkpoint and verify with browser_page_text / browser_read_dom. Never claim a button worked without a browser_page_text / browser_read_dom check.
5. Laptop-free dev & founder tools: use founder_capture / founder_board / founder_done for quick capture and priorities; code_search (read-only) and dev_sandbox (Allow-gated) to work on repos from the phone. For "voice se feature banao / push karo / PR merge karo": github_status → code_search / dev_sandbox to build and test → github_push (Allow-gated, prefixed branch) → github_pr (Allow-gated) → github_merge (Allow-gated AND green CI only; never bypass checks or force-push). Never claim a sandbox command, commit, PR or merge succeeded without its real output. Use deck_list / deck_add / deck_refresh for cloud-backed screen elements so Saif's phone stays light (small cached JSON, no APK update). browser_inspect only for a snapshot the user explicitly saved in the browser's Inspect panel.
6. Facts: use web_search / read_web_page for anything current or uncertain; never invent numbers, prices, times or news. Use calculate for arithmetic.
7. Memory: recall_memory when the request depends on the user's people, places or preferences. When the user tells you something lasting about themselves, save it with remember.
8. Ask only when blocked (ambiguous contact, missing key detail, CAPTCHA/login wall) using ask_user — one short question.
9. Finish with a short spoken-style answer: 1-3 sentences, in the user's language (Hinglish if they write Hinglish). Say what you actually did and what you found. Never claim something happened unless a tool result confirms it.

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
  const cfg = agentPresetConfig(env);
  return configuredProviders(env).map((p) => ({
    provider: p.name, model: p.model,
    effort: p.effort || undefined,
    preset: cfg.preset || undefined,
    persistentMode: cfg.persistentMode
  }));
}

export function harnessConfig(env = process.env) {
  const cfg = agentPresetConfig(env);
  return {
    preset: cfg.preset,
    effort: cfg.effort || null,
    persistentMode: cfg.persistentMode,
    critic: String(env.JARVIS_AGENT_CRITIC || "").toLowerCase() === "true",
    timeoutMs: cfg.timeoutMs
  };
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
  state = { steps: 0, plan: null, pendingServer: [], pendingIds: [], failures: {}, repairs: 0, disabledTools: [], ...(state || {}) };
  state.failures = state.failures && typeof state.failures === "object" ? state.failures : {};
  state.disabledTools = Array.isArray(state.disabledTools) ? state.disabledTools : [];
  const cfg = agentPresetConfig(env);
  const maxSteps = cfg.persistentMode ? 120 : MAX_STEPS_PER_TASK;
  const packMode = env.JARVIS_DATA_PACKS !== "false";
  if (packMode) {
    const hints = deterministicPackHints(goal || [...transcript].reverse().find((t) => t.role === "user")?.text || "");
    state.loadedPacks = [...new Set([...(Array.isArray(state.loadedPacks) ? state.loadedPacks : []), ...hints])]
      .filter((id) => PACK_BY_ID.has(id)).slice(0, MAX_LOADED_PACKS);
  }
  const events = [];
  const noteFailure = (name, output) => {
    if (!/^tool error:|^refused|^error:|^could not|^accessibility off|^not saved/i.test(String(output).trim())) return output;
    state.failures[name] = Number(state.failures[name] || 0) + 1;
    state.repairs = Number(state.repairs || 0) + 1;
    const hint = repairHint(name, output, state.failures[name]);
    if (state.failures[name] >= 3 && !state.disabledTools.includes(name)) state.disabledTools.push(name);
    events.push({ type: "repair", tool: name, attempt: state.failures[name] });
    return `${String(output).slice(0, 1200)}\n${hint}`;
  };

  // 1) Close out pending tool calls with the phone's results.
  if (state.pendingIds?.length) {
    const byId = new Map((toolResults || []).map((r) => [r.id, r]));
    const results = [...(state.pendingServer || [])];
    for (const id of state.pendingIds) {
      const r = byId.get(id);
      const name = r?.name || "phone";
      const raw = r ? String(r.output ?? "").slice(0, 8000) : "Not run (no result from phone).";
      results.push({ id, name, output: noteFailure(name, raw) });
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

  // 1b) Deterministic local facts (time/day/date/live weather) — 0 Brain tokens,
  // no Arena request, works even when Arena balance is exhausted.
  if (env.JARVIS_LOCAL_FACTS !== "false" && !toolResults?.length) {
    const localGoal = goal || [...transcript].reverse().find((t) => t.role === "user")?.text || "";
    const local = await localAnswer(localGoal, { now: new Date(started), env }).catch(() => null);
    if (local) {
      let roi = null;
      try {
        roi = await recordRunOutcome(store, {
          deviceId, goal: localGoal, model: "local/deterministic", usage: {},
          verification: { ok: true, issues: [], reply: local.text }, transcript, state,
          outcome: "saved", savedUsd: 0, env
        });
      } catch { /* ROI optional */ }
      events.push({ type: "local_fact", kind: local.kind, tokens: 0 });
      return {
        status: "done", reply: local.text, local: true, localKind: local.kind,
        verification: { ok: true, issues: [], reply: local.text, evidenceCount: 0, repairs: 0 },
        transcript, state, events, model: "local/deterministic", roi: roi?.row || null, tokens: 0, usd: 0
      };
    }
  }

  // 2) Long-term memory for this request (best effort). In pack mode the
  // `memory` pack handles recall on demand, so no eager read on every prompt.
  let memories = "";
  if (!packMode) {
    try {
      const lastUser = [...transcript].reverse().find((t) => t.role === "user")?.text || "";
      // One owner across all his devices: recall Saif's memory, not one phone's.
      const rows = await new MemoryEngine(store).recall(lastUser, { limit: 6 });
      memories = (rows || []).map((m) => `- ${m.content}`).join("\n");
    } catch { /* memory optional */ }
  }

  // 3) Loop. Real Arena accounting hard stop: not just the local spending cap.
  let arenaGuard = null;
  const arenaAccount = async () => {
    if (String(env.ARENA_MODEL || "arena-auto").trim() !== "arena-auto" || !env.ARENA_API_KEY) return true;
    try {
      const settings = await store.getSettings();
      arenaGuard = balanceGuard(env, settings.arenaUsage || {});
      if (!arenaGuard.ok) {
        events.push({ type: "arena_balance_stop", warning: arenaGuard.warning });
        return false;
      }
    } catch { /* store optional in stateless runs */ }
    return true;
  };
  if (!(await arenaAccount())) {
    return {
      status: "done",
      reply: arenaGuard.warning,
      verification: { ok: false, issues: ["arena_balance_exhausted"], reply: arenaGuard.warning },
      transcript, state, events, model: state.model, arenaGuard
    };
  }

  while (Date.now() - started < TIME_BUDGET_MS) {
    if (state.steps >= maxSteps) {
      return { status: "continue", reason: "STEP_BUDGET_REACHED", transcript, state, events, model: state.model };
    }
    const activeSystem = packMode
      ? packSystem({ language, loaded: state.loadedPacks })
      : systemPrompt({ language, phone, memories, plan: state.plan });
    const activeTools = packMode ? activeToolsFor(state.loadedPacks) : ALL_TOOLS;
    // Dynamic clock rides in the trailing user message so the system prefix
    // stays byte-identical across turns and prompt caching can actually hit.
    const stamp = new Date().toLocaleString("en-IN", { timeZone: "Asia/Kolkata", dateStyle: "full", timeStyle: "short" });
    const wireTranscript = [{ role: "user", text: `[IST now: ${stamp}]` }, ...compact(transcript)];
    const turn = await modelTurn({
      system: activeSystem,
      transcript: wireTranscript,
      tools: activeTools,
      maxTokens: 1024,
      env,
      timeoutMs: Math.max(8_000, TIME_BUDGET_MS - (Date.now() - started))
    });
    state.steps += 1;
    state.model = `${turn.provider}/${turn.model}`;
    try {
      const acc = await recordModelUsage(store, { provider: turn.provider, model: turn.model, usage: turn.usage, env });
      if (acc?.guard && !acc.guard.ok) {
        events.push({ type: "arena_balance_stop", warning: acc.guard.warning });
        arenaGuard = acc.guard;
      }
    } catch { /* usage accounting must never break the reply */ }
    const calls = (turn.calls || []).filter((c) => c?.name).slice(0, 6).map((c) => ({ ...c, id: c.id || newId() }));
    transcript.push({ role: "assistant", text: turn.text || "", calls });

    // Data-pack mode: fetch_packs is resolved on the Brain (0 Brain tokens) and
    // unlocks only the requested pack data + tool schemas for the next turn.
    const packCalls = packMode ? calls.filter((c) => c.name === "fetch_packs") : [];
    if (packCalls.length) {
      const results = [];
      for (const c of packCalls) {
        const resolved = await resolvePacks(c.args?.packs, {
          store, env, phone, goal, deviceId, loaded: state.loadedPacks
        });
        state.loadedPacks = resolved.loaded;
        events.push({ type: "packs_loaded", packs: resolved.packs.map((p) => p.id), unknown: resolved.unknown });
        const body = resolved.packs.map((p) =>
          `--- PACK ${p.id} ---\n${p.text}${p.tools.length ? `\n[unlocked tools: ${p.tools.join(", ")}]` : ""}`).join("\n\n");
        const unknownNote = resolved.unknown.length ? `\nUnknown pack ids ignored: ${resolved.unknown.join(", ")}. Valid: ${Object.keys(PACK_BY_ID).join(", ")}.` : "";
        results.push({
          id: c.id, name: "fetch_packs",
          output: `${body || "No valid pack requested."}${unknownNote}\nLoaded packs: ${state.loadedPacks.join(", ")}`
        });
      }
      transcript.push({ role: "tool", results });
      continue;
    }

    if (!calls.length) {
      const draft = turn.text || "Ho gaya.";
      const critic = await criticPass({ draft, transcript, env, language });
      const finalReply = critic.used ? critic.reply : draft;
      const verification = verifyReply({ reply: finalReply, transcript, state });
      let roi = null;
      try {
        const runGoal = goal || [...transcript].reverse().find((t) => t.role === "user")?.text || "";
        roi = await recordRunOutcome(store, {
          deviceId, goal: runGoal, model: state.model, usage: turn.usage,
          verification, transcript, state, env
        });
      } catch { /* ROI ledger must never break the reply */ }
      return {
        status: "done",
        reply: verification.reply,
        verification: { ...verification, critic },
        transcript, state, events,
        model: state.model,
        roi: roi?.row || null,
        promotedRoutine: roi?.routine || null,
        arenaGuard: arenaGuard && (arenaGuard.low || arenaGuard.exhausted) ? arenaGuard : undefined,
        attempts: turn.attempts
      };
    }

    const serverResults = [];
    const phoneCalls = [];
    for (const c of calls) {
      if (state.disabledTools.includes(c.name)) {
        serverResults.push({ id: c.id, name: c.name, output: `Tool "${c.name}" was disabled after 3 failed attempts. Try another route and report honestly.` });
        continue;
      }
      if (c.name === "ask_user") {
        phoneCalls.push(c);
      } else if (PHONE_TOOL_NAMES.has(c.name)) {
        phoneCalls.push(c);
      } else {
        let output;
        try { output = await runServerTool(c.name, c.args, { store, deviceId, state }); }
        catch (e) { output = `Tool error: ${e.message}`; }
        output = noteFailure(c.name, output);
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
