/**
 * MARCUS X — Tracing, cost accounting and budget guard.
 * Har model call record hota hai; store.addTrace available ho to persist, warna memory me.
 */
import crypto from "node:crypto";
import { ModelUnavailable } from "./models.mjs";
import { estimatedCostUsd } from "./spending-guard.mjs";

export function promptHash(text) {
  return crypto.createHash("sha256").update(String(text || "")).digest("hex").slice(0, 16);
}

export async function traceCall({
  store = null,
  route = "unknown",
  task = "unknown",
  provider,
  model,
  usage = {},
  latencyMs = 0,
  toolCalls = [],
  error = null,
  promptHash: hash = null,
  sessionId = null
}) {
  const record = {
    id: `trace_${crypto.randomBytes(6).toString("hex")}`,
    session_id: sessionId,
    route,
    task,
    provider: provider || null,
    model: model || null,
    input_tokens: Number(usage.input || 0),
    output_tokens: Number(usage.output || 0),
    cache_read_tokens: Number(usage.cacheRead || 0),
    cost_usd: Number(estimatedCostUsd(model, usage).toFixed(6)),
    cost_estimate: "conservative_local_not_provider_invoice",
    latency_ms: Math.round(latencyMs),
    prompt_hash: hash,
    tool_calls: Array.isArray(toolCalls) ? toolCalls.slice(0, 20) : [],
    error: error ? String(error).slice(0, 500) : null,
    created_at: new Date().toISOString()
  };
  try {
    if (store && typeof store.addTrace === "function") {
      await store.addTrace(record);
    } else if (store && typeof store.addLog === "function") {
      store.addLog(
        error ? "warn" : "info",
        "llm",
        `${route}/${task} ${model || "no-model"} ${record.input_tokens}in/${record.output_tokens}out $${record.cost_usd}`
      );
    }
  } catch {
    // Tracing kabhi bhi main flow ko nahi rokta.
  }
  return record;
}

export async function spendSince(store, sinceMs) {
  try {
    if (store && typeof store.sumTraceCostSince === "function") {
      return Number(await store.sumTraceCostSince(sinceMs)) || 0;
    }
  } catch {
    // ignore
  }
  return 0;
}

export async function budgetStatus(store, cfg, now = new Date()) {
  const dayMs = 24 * 60 * 60 * 1000;
  const monthMs = 30 * dayMs;
  const [daily, monthly] = await Promise.all([
    spendSince(store, now.getTime() - dayMs),
    spendSince(store, now.getTime() - monthMs)
  ]);
  const dailyLimit = Number(cfg?.budget?.dailyUsd ?? 0);
  const monthlyLimit = Number(cfg?.budget?.monthlyUsd ?? 0);
  const configured = dailyLimit > 0 || monthlyLimit > 0;
  const hardStop = cfg?.budget?.hardStop !== false;
  const over = (dailyLimit > 0 && daily >= dailyLimit) || (monthlyLimit > 0 && monthly >= monthlyLimit);
  return {
    // Zero is "not configured", not an unlimited/healthy budget. The newer
    // spending guard remains the authoritative pre-fetch enforcement layer.
    ok: hardStop ? configured && !over : !over,
    configured,
    hardStop,
    spentDaily: Number(daily.toFixed(4)),
    spentMonthly: Number(monthly.toFixed(4)),
    dailyLimit,
    monthlyLimit,
    source: "local_trace_estimates_not_provider_balance"
  };
}

export function assertBudget(store, cfg, now) {
  return budgetStatus(store, cfg, now).then((status) => {
    if (!status.ok) {
      throw new ModelUnavailable(
        `LLM budget exceeded (daily $${status.spentDaily}/$${status.dailyLimit}, monthly $${status.spentMonthly}/$${status.monthlyLimit}). ` +
          "Deterministic planner remains available."
      );
    }
    return status;
  });
}
