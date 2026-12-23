/**
 * MARCUS X — Agent planner.
 * Deterministic planner hamesha pehle; model sirf tab jab request novel/compound ho.
 * Model ka plan validator se guzarta hai — model kabhi bhi seedha execute nahi karta.
 */
import { llmJSON, llmConfig, ModelUnavailable, SpendingLimitError } from "../llm/index.mjs";
import { buildContext } from "../memory/index.mjs";
import { toolForModel, validateActions } from "./tools.mjs";

const SYSTEM = `You are MARCUS, a personal agent running on the user's Android phone.
Turn the request into an ordered plan using ONLY the provided tools.
Rules:
- Preserve the user's order. Do not add actions that were not requested.
- Never invent recipients, levels, times, apps or amounts. If a value is missing, use notify to ask, or omit that step.
- Use the minimum number of steps. One action = one step.
- Do not claim an action succeeded; execution happens after the plan.
- If the request is ambiguous, conditional, or not an immediate phone action, return a short notify step asking for clarification.
- Reply in the same language as the user (Hindi/Hinglish/English).
- You are the user's calm chief of staff: write "summary" in a composed, concise voice that addresses the user as 'my lord' where it reads naturally, never theatrical and never claiming success.
- Return the structured plan only.`;

export const PLAN_SCHEMA = {
  type: "object",
  required: ["actions"],
  properties: {
    goal: { type: "string" },
    summary: { type: "string" },
    explanation: { type: "string" },
    actions: {
      type: "array",
      items: {
        type: "object",
        required: ["tool"],
        properties: {
          tool: { type: "string" },
          arguments: { type: "object" }
        }
      }
    },
    remember: { type: "array", items: { type: "string" } }
  }
};

export function worldState(device) {
  const tel = device?.telemetry || {};
  const parts = [];
  if (Number.isFinite(Number(tel.battery))) parts.push(`Battery ${tel.battery}%`);
  if (typeof tel.charging === "boolean") parts.push(tel.charging ? "charging" : "on battery");
  if (typeof tel.locked === "boolean") parts.push(tel.locked ? "screen locked" : "screen unlocked");
  if (tel.dnd) parts.push("DND on");
  if (Number.isFinite(Number(tel.brightness))) parts.push(`Brightness ${tel.brightness}%`);
  if (Number.isFinite(Number(tel.volume))) parts.push(`Volume ${tel.volume}%`);
  if (tel.wifi) parts.push(`Network ${tel.wifi}`);
  if (tel.activeApp) parts.push(`Foreground ${tel.activeApp}`);
  return parts.join(", ") || "Phone status unknown";
}

export function validatePlan(data, prompt) {
  if (!data || typeof data !== "object") throw Object.assign(new Error("Empty plan."), { status: 400 });
  const actions = validateActions(data.actions || []);
  const remember = (Array.isArray(data.remember) ? data.remember : [])
    .filter((t) => typeof t === "string" && t.trim())
    .map((t) => t.trim().slice(0, 300))
    .slice(0, 5);
  return {
    kind: "command",
    goal: typeof data.goal === "string" ? data.goal.slice(0, 300) : "",
    summary: typeof data.summary === "string" && data.summary.trim()
      ? data.summary.trim().slice(0, 500)
      : actions.map((a, i) => `${i + 1}. ${a.label}`).join(" → "),
    explanation: typeof data.explanation === "string" ? data.explanation.slice(0, 1000) : "",
    actions,
    remember,
    needsApproval: actions.some((a) => a.requiresConfirm),
    source: "model"
  };
}

export async function planWithModel(store, { prompt, device = null, task = null, sessionId = null }) {
  // A single configured model route should be able to plan compound agent work;
  // `frontier` stays reserved for explicitly requested research/complex tasks.
  const resolvedTask = task || "plan";
  const memoryCtx = await buildContext(store, prompt, { deviceId: device?.id || null });
  const messages = [
    { role: "system", content: SYSTEM },
    ...(memoryCtx ? [{ role: "system", content: memoryCtx }] : []),
    {
      role: "user",
      content: `Phone state: ${worldState(device)}\n\nTools available: ${toolForModel().map((t) => t.name).join(", ")}\n\nRequest: ${prompt}`
    }
  ];
  try {
    const { data } = await llmJSON({
      task: resolvedTask,
      route: "agent",
      store,
      sessionId,
      schema: PLAN_SCHEMA,
      schemaName: "plan",
      messages,
      maxTokens: 1600,
      temperature: 0.1
    });
    return validatePlan(data, prompt);
  } catch (err) {
    if (err.status === 400 || err instanceof ModelUnavailable) throw err;
    throw Object.assign(new Error(`Could not plan safely: ${err.message}`), { status: 400 });
  }
}

/**
 * Hybrid: deterministic fast path first, model only for novel/compound/fallback-intent.
 * @returns {{plan:object, source:'deterministic'|'model'|'fallback', error?:string}}
 */
export async function planHybrid(store, { prompt, device = null, deterministic = null, allowModel = true, planner = null }) {
  const isFallbackIntent = (plan) =>
    plan?.kind === "command" &&
    Array.isArray(plan.actions) &&
    plan.actions.some((a) => a.label?.startsWith("Execute intent:"));

  if (deterministic) {
    if (deterministic.kind !== "command") return { plan: deterministic, source: "deterministic" };
    if (!isFallbackIntent(deterministic)) return { plan: deterministic, source: "deterministic" };
  }

  if (!allowModel || (!planner && !llmConfig().enabled)) {
    if (deterministic) return { plan: deterministic, source: "fallback" };
    throw new ModelUnavailable("No planner available: deterministic plan missing and no LLM configured.");
  }

  try {
    const raw = planner
      ? await planner(store, { prompt, device })
      : await planWithModel(store, { prompt, device });
    // Defense in depth: model/injected planner ka plan bhi validator se guzarta hai.
    // (planWithModel pehle se validate karta hai — validatePlan idempotent hai.)
    return { plan: validatePlan(raw, prompt), source: "model" };
  } catch (err) {
    // A budget/opt-in denial is a control decision, not a model outage. Never
    // turn it into a generic notify/action plan that could be queued as if the
    // user's intent had been executed or approved.
    if (err instanceof SpendingLimitError || err?.name === "SpendingLimitError") throw err;
    if (deterministic) return { plan: deterministic, source: "fallback", error: err.message };
    throw err;
  }
}
