/**
 * JARVIS X — Goals: long-horizon targets ko milestones/tasks me todo.
 * Model available ho to Opus/Fable breakdown karta hai; warna deterministic template.
 */
import { makeId } from "../store.mjs";
import { llmJSON, llmConfig, ModelUnavailable } from "../llm/index.mjs";

const BREAKDOWN_SCHEMA = {
  type: "object",
  required: ["milestones"],
  properties: {
    summary: { type: "string" },
    milestones: {
      type: "array",
      items: {
        type: "object",
        required: ["title"],
        properties: {
          title: { type: "string" },
          detail: { type: "string" },
          timeframe: { type: "string" }
        }
      }
    }
  }
};

export async function breakdownGoal(text, { store = null } = {}) {
  if (!llmConfig().enabled) throw new ModelUnavailable("No LLM provider configured.");
  const { data } = await llmJSON({
    task: "plan_hard",
    route: "proactive",
    store,
    schema: BREAKDOWN_SCHEMA,
    schemaName: "breakdown",
    messages: [
      {
        role: "system",
        content:
          "You break a long-term personal goal into 3-6 concrete milestones. Each milestone must be actionable, specific and time-bound. No fluff. Return the structured breakdown only."
      },
      { role: "user", content: text }
    ],
    maxTokens: 1200
  });
  const milestones = Array.isArray(data.milestones) ? data.milestones : [];
  return {
    summary: typeof data.summary === "string" ? data.summary.slice(0, 300) : "",
    milestones: milestones
      .filter((m) => m && typeof m.title === "string" && m.title.trim())
      .map((m) => ({
        title: m.title.trim().slice(0, 200),
        detail: typeof m.detail === "string" ? m.detail.trim().slice(0, 500) : "",
        timeframe: typeof m.timeframe === "string" ? m.timeframe.trim().slice(0, 80) : ""
      }))
      .slice(0, 6)
  };
}

export async function createGoal(store, { title, deviceId = "auto", useModel = true }) {
  const clean = String(title || "").trim().slice(0, 200);
  if (!clean) throw Object.assign(new Error("Goal title is required."), { status: 400 });
  let breakdown = { summary: "", milestones: [] };
  if (useModel) {
    try {
      breakdown = await breakdownGoal(clean, { store });
    } catch (err) {
      if (!(err instanceof ModelUnavailable)) throw err;
    }
  }
  if (!breakdown.milestones.length) {
    breakdown.milestones = [
      { title: `Define the first small step for "${clean}"`, detail: "", timeframe: "this week" },
      { title: `Review progress on ${clean}`, detail: "", timeframe: "weekly" }
    ];
  }
  return store.createGoal({
    id: makeId("goal"),
    title: clean,
    status: "active",
    target_device_id: deviceId,
    plan: breakdown,
    milestones: breakdown.milestones,
    last_nudge_at: null
  });
}

/** Deterministic nudge candidates: goals + aaj ke tasks. */
export async function candidateNudges(store, now = new Date()) {
  const settings = await store.getSettings();
  const zone = settings.timezone || "Asia/Kolkata";
  const dayKey = new Date(now).toISOString().slice(0, 10);
  const candidates = [];

  const goals = await store.listGoals();
  for (const goal of goals) {
    if (goal.status !== "active") continue;
    const last = goal.last_nudge_at ? new Date(goal.last_nudge_at).getTime() : 0;
    const ageHours = (now.getTime() - last) / 3_600_000;
    if (ageHours < 20) continue;
    const next = (goal.milestones || []).find((m) => m && m.title) || { title: goal.title };
    candidates.push({
      kind: "goal",
      goal_id: goal.id,
      device_id: goal.target_device_id || "auto",
      text: `Goal "${goal.title}": agla step — ${next.title}`.slice(0, 240),
      score: 0.7
    });
  }

  const tasks = await store.listTasks();
  for (const task of tasks) {
    if (!task.enabled) continue;
    if (task.schedule_type === "once" && task.run_at) {
      const runDay = new Date(task.run_at).toISOString().slice(0, 10);
      if (runDay === dayKey) {
        candidates.push({
          kind: "task",
          device_id: task.target_device_id || "auto",
          text: `Aaj scheduled: ${task.name}`.slice(0, 240),
          score: 0.5
        });
      }
    }
  }
  return candidates.sort((a, b) => b.score - a.score);
}

export async function generateNudges(store, { now = new Date(), maxPerDay = 3 } = {}) {
  const settings = await store.getSettings();
  if (settings.proactive?.enabled === false) return [];
  const already = await store.countNudgesSince(now.getTime() - 24 * 3_600_000);
  const budget = Math.max(0, maxPerDay - already);
  if (!budget) return [];
  const candidates = await candidateNudges(store, now);
  const picked = candidates.slice(0, budget);
  for (const n of picked) {
    await store.createNudge({ ...n, score: n.score, status: "pending" });
    if (n.goal_id) {
      const goal = await store.getGoal(n.goal_id);
      if (goal) await store.updateGoal(goal.id, { last_nudge_at: now.toISOString() });
    }
  }
  return picked;
}

/** Nudges ko device commands me badlo (phone deliver karega). */
export async function deliverNudges(store, nudges = []) {
  const delivered = [];
  for (const nudge of nudges) {
    const cmd = await store.createCommand({
      id: makeId("cmd"),
      prompt: `[Nudge] ${nudge.text}`,
      summary: nudge.text,
      source: "proactive",
      device_id: nudge.device_id || "auto",
      device_name: "Jarvis Proactive",
      actions: [
        {
          type: "notify",
          title: "J.A.R.V.I.S.",
          message: nudge.text,
          label: `Nudge: ${nudge.text}`,
          requiresUnlock: false
        }
      ],
      status: nudge.device_id && nudge.device_id !== "auto" ? "queued" : "completed",
      result_message: "Proactive nudge"
    });
    await store.updateNudge(nudge.id, { status: "delivered", delivered_at: new Date().toISOString() });
    delivered.push(cmd.id);
  }
  return delivered;
}
