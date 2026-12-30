/**
 * MARCUS Genius — persistent long-horizon harness runs.
 *
 * A run checkpoints the full Harness transcript + state in the server store so
 * a multi-hour / multi-device task can continue later from exactly where it
 * stopped. Every /step is bounded by the same 42s Vercel budget: nothing runs
 * invisibly in the background, and sensitive phone actions still require the
 * phone's Allow prompt when the step resumes.
 */
import { makeId } from "../store.mjs";
import { runHarness } from "./index.mjs";

const DEFAULT_MAX_STEPS = 120;
const DEFAULT_TTL_HOURS = 24;

export function runLimits(env = process.env) {
  const maxStepsRaw = Number(env.JARVIS_AGENT_RUN_MAX_STEPS);
  const ttlRaw = Number(env.JARVIS_AGENT_RUN_TTL_HOURS);
  return {
    maxSteps: Number.isFinite(maxStepsRaw) && maxStepsRaw >= 1 ? Math.min(600, Math.floor(maxStepsRaw)) : DEFAULT_MAX_STEPS,
    ttlHours: Number.isFinite(ttlRaw) && ttlRaw >= 1 ? Math.min(168, Math.floor(ttlRaw)) : DEFAULT_TTL_HOURS
  };
}

export async function createAgentRun(store, { title, goal, deviceId = "auto", phone = null, language = "Hinglish", env = process.env } = {}) {
  const cleanTitle = String(title || goal || "").trim().slice(0, 200);
  const cleanGoal = String(goal || title || "").trim().slice(0, 4000);
  if (!cleanTitle || !cleanGoal) {
    throw Object.assign(new Error("title or goal is required"), { status: 400 });
  }
  const limits = runLimits(env);
  const now = new Date().toISOString();
  return store.createAgentRun({
    id: makeId("run"),
    device_id: String(deviceId || "auto").slice(0, 80),
    title: cleanTitle,
    status: "active",
    transcript: [{ role: "user", text: cleanGoal }],
    state: { steps: 0, failures: {}, repairs: 0, disabledTools: [] },
    progress: [{ at: now, step: 0, status: "created", text: "Goal checkpointed. Send /step to advance." }],
    pending_action: null,
    last_reply: "",
    steps: 0,
    max_steps: limits.maxSteps,
    expires_at: new Date(Date.now() + limits.ttlHours * 3_600_000).toISOString()
  });
}

export async function advanceAgentRun(store, { id, toolResults = [], goal = "", phone = null, language = "Hinglish", env = process.env } = {}) {
  const run = await store.getAgentRun(String(id || ""));
  if (!run) return null;
  if (run.status === "paused" || run.status === "done" || run.status === "expired") {
    return { run, result: { status: run.status, reason: run.stop_reason || "RUN_CLOSED" } };
  }
  if (run.expires_at && Date.now() > Date.parse(run.expires_at)) {
    const paused = await store.updateAgentRun(run.id, { status: "expired", stop_reason: "TTL_EXPIRED" });
    return { run: paused, result: { status: "expired", reason: "TTL_EXPIRED" } };
  }
  if (Number(run.steps || 0) >= Number(run.max_steps || 120)) {
    const paused = await store.updateAgentRun(run.id, { status: "paused", stop_reason: "STEP_LIMIT_REACHED" });
    return { run: paused, result: { status: "paused", reason: "STEP_LIMIT_REACHED" } };
  }
  if (run.status === "waiting_phone" && !(Array.isArray(toolResults) && toolResults.length)) {
    return {
      run,
      result: { status: "phone", reason: "PENDING_PHONE_TOOLS", calls: run.pending_action?.calls || [], say: run.pending_action?.say || "" }
    };
  }

  const transcript = Array.isArray(run.transcript) ? run.transcript : [];
  if (goal && String(goal).trim()) transcript.push({ role: "user", text: String(goal).trim().slice(0, 4000) });
  const result = await runHarness({
    goal: "",
    transcript,
    state: run.state || {},
    toolResults: Array.isArray(toolResults) ? toolResults : [],
    phone, language, store, deviceId: run.device_id, env
  });

  const statusMap = { done: "done", ask: "waiting_user", phone: "waiting_phone", continue: "active", error: "error" };
  const step = Number(run.steps || 0) + 1;
  const lastEvent = Array.isArray(result.events) ? result.events[result.events.length - 1] : null;
  const entry = {
    at: new Date().toISOString(),
    step,
    status: result.status,
    tool: lastEvent?.tool || null,
    repair: lastEvent?.type === "repair" ? lastEvent.tool : null,
    model: result.model || null,
    text: String(result.reply || result.question || result.reason || result.error || "").slice(0, 240)
  };
  const patch = {
    transcript: result.transcript,
    state: result.state,
    status: statusMap[result.status] || "active",
    steps: step,
    last_reply: String(result.reply || result.question || "").slice(0, 2000),
    last_error: result.error ? String(result.error).slice(0, 400) : null,
    pending_action: result.status === "phone"
      ? { calls: result.calls, say: result.say }
      : result.status === "ask"
        ? { question: result.question, askId: result.askId }
        : null,
    progress: [...(Array.isArray(run.progress) ? run.progress : []), entry].slice(-40)
  };
  const updated = await store.updateAgentRun(run.id, patch);
  return { run: updated, result: { ...result, runId: run.id, runStatus: patch.status, step } };
}

export async function pauseAgentRun(store, id, reason = "USER_PAUSED") {
  const run = await store.getAgentRun(String(id || ""));
  if (!run) return null;
  return store.updateAgentRun(run.id, { status: "paused", stop_reason: String(reason).slice(0, 80), pending_action: null });
}
