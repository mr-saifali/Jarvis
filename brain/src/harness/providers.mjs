/**
 * MARCUS Harness — native multi-turn tool calling for Anthropic, OpenAI and
 * Hugging Face (OpenAI-compatible router). Every request goes through the
 * existing fail-closed SpendingGuard before anything is sent.
 *
 * Frontier presets (Astra 6 / Codex / Claude Opus) only choose explicit model
 * IDs and reasoning effort. They never infer a provider, never embed a key,
 * and never bypass the spending guard. Keys stay on the server.
 *
 * Transcript format (provider-neutral, kept by the phone between calls):
 *   { role: "user", text }
 *   { role: "assistant", text, calls: [{ id, name, args }] }
 *   { role: "tool", results: [{ id, name, output }] }
 */
import { getSpendingGuard, assertExplicitRoute } from "../llm/spending-guard.mjs";

export const AGENT_PRESETS = {
  astra: { provider: "openai", model: "gpt-6.3-astra", effort: "high", defaultOrder: "openai,anthropic,huggingface" },
  codex: { provider: "openai", model: "gpt-6.3-astra", effort: "xhigh", defaultOrder: "openai,anthropic,huggingface" },
  opus: { provider: "anthropic", model: "claude-opus-5-6", effort: "", defaultOrder: "anthropic,openai,huggingface" },
  balanced: { provider: "anthropic", model: "claude-sonnet-5-5", effort: "", defaultOrder: "anthropic,openai,huggingface" }
};

export const REASONING_EFFORTS = new Set(["low", "medium", "high", "xhigh", "max"]);
const REASONING_MODEL_RE = /\b(gpt-[56]|o[134]|codex|astra|reason)/i;
const MODEL_UNAVAILABLE_RE = /model_not_found|invalid_model|does not exist|unknown model|not available|model .* not found/i;

export function agentPresetConfig(env = process.env) {
  const presetName = String(env.JARVIS_AGENT_PRESET || "").trim().toLowerCase();
  const preset = AGENT_PRESETS[presetName] || null;
  const effortRaw = String(env.JARVIS_AGENT_REASONING_EFFORT || "").trim().toLowerCase();
  const effort = REASONING_EFFORTS.has(effortRaw) ? effortRaw : (preset?.effort || "");
  const persistentMode = String(env.JARVIS_AGENT_PERSISTENT_MODE || "").toLowerCase() === "true";
  const rawTimeout = Number(env.JARVIS_AGENT_TIMEOUT_MS);
  const timeoutMs = Number.isFinite(rawTimeout) && rawTimeout >= 8_000
    ? Math.min(180_000, Math.floor(rawTimeout))
    : (persistentMode ? 90_000 : 40_000);
  return { preset: presetName || null, presetInfo: preset, effort, persistentMode, timeoutMs };
}

export function configuredProviders(env = process.env) {
  const cfg = agentPresetConfig(env);
  const preset = cfg.presetInfo;
  const anthropicModel = env.ANTHROPIC_MODEL || (preset?.provider === "anthropic" ? preset.model : "");
  const openaiModel = env.OPENAI_MODEL || (preset?.provider === "openai" ? preset.model : "");
  const effort = cfg.effort;
  const all = {
    anthropic: env.ANTHROPIC_API_KEY && anthropicModel ? {
      name: "anthropic", apiKey: env.ANTHROPIC_API_KEY, model: anthropicModel,
      baseUrl: (env.ANTHROPIC_BASE_URL || "https://api.anthropic.com").replace(/\/+$/, ""),
      effort: ""
    } : null,
    openai: env.OPENAI_API_KEY && openaiModel ? {
      name: "openai", apiKey: env.OPENAI_API_KEY, model: openaiModel,
      baseUrl: (env.OPENAI_BASE_URL || "https://api.openai.com/v1").replace(/\/+$/, ""),
      effort: REASONING_MODEL_RE.test(openaiModel) ? effort : ""
    } : null,
    huggingface: (env.HF_TOKEN || env.HUGGINGFACE_API_KEY) && env.HF_MODEL ? {
      name: "huggingface", apiKey: env.HF_TOKEN || env.HUGGINGFACE_API_KEY, model: env.HF_MODEL,
      baseUrl: (env.HF_BASE_URL || "https://router.huggingface.co/v1").replace(/\/+$/, ""),
      effort: REASONING_MODEL_RE.test(env.HF_MODEL) ? effort : ""
    } : null,
    // Arena API: one key for many labs, OpenAI-compatible gateway.
    arena: env.ARENA_API_KEY ? {
      name: "arena", apiKey: env.ARENA_API_KEY, model: String(env.ARENA_MODEL || "arena-auto").trim(),
      baseUrl: (env.ARENA_BASE_URL || "https://api.arena.ai/v1").replace(/\/+$/, ""),
      effort: REASONING_MODEL_RE.test(env.ARENA_MODEL || "") ? effort : ""
    } : null
  };
  const baseOrder = preset?.defaultOrder || "anthropic,openai,huggingface";
  // With an Arena key and no explicit order, Arena goes first; the other
  // configured providers stay behind it as fallback.
  const defaultOrder = env.ARENA_API_KEY ? `arena,${baseOrder}` : baseOrder;
  const order = String(env.JARVIS_AGENT_PROVIDERS || defaultOrder)
    .split(",").map((s) => s.trim().toLowerCase()).filter(Boolean);
  return order.map((n) => all[n]).filter(Boolean);
}

/* ---------- format conversion ---------- */

function toAnthropic(transcript) {
  const out = [];
  for (const t of transcript) {
    if (t.role === "user") out.push({ role: "user", content: [{ type: "text", text: t.text || "" }] });
    else if (t.role === "assistant") {
      const content = [];
      if (t.text) content.push({ type: "text", text: t.text });
      for (const c of t.calls || []) content.push({ type: "tool_use", id: c.id, name: c.name, input: c.args || {} });
      if (content.length) out.push({ role: "assistant", content });
    } else if (t.role === "tool") {
      out.push({
        role: "user",
        content: (t.results || []).map((r) => ({ type: "tool_result", tool_use_id: r.id, content: String(r.output ?? "").slice(0, 12000) }))
      });
    }
  }
  // Anthropic needs alternating roles: merge consecutive same-role turns.
  const merged = [];
  for (const m of out) {
    const last = merged[merged.length - 1];
    if (last && last.role === m.role) last.content.push(...m.content);
    else merged.push({ role: m.role, content: [...m.content] });
  }
  return merged;
}

function toOpenAI(system, transcript) {
  const out = [{ role: "system", content: system }];
  for (const t of transcript) {
    if (t.role === "user") out.push({ role: "user", content: t.text || "" });
    else if (t.role === "assistant") {
      out.push({
        role: "assistant",
        content: t.text || null,
        ...(t.calls?.length ? { tool_calls: t.calls.map((c) => ({ id: c.id, type: "function", function: { name: c.name, arguments: JSON.stringify(c.args || {}) } })) } : {})
      });
    } else if (t.role === "tool") {
      for (const r of t.results || []) out.push({ role: "tool", tool_call_id: r.id, content: String(r.output ?? "").slice(0, 12000) });
    }
  }
  return out;
}

/* ---------- one model turn ---------- */

async function callAnthropic(p, { system, transcript, tools, maxTokens, signal }) {
  const res = await fetch(`${p.baseUrl}/v1/messages`, {
    method: "POST",
    redirect: "error",
    signal,
    headers: { "content-type": "application/json", "x-api-key": p.apiKey, "anthropic-version": "2023-06-01" },
    body: JSON.stringify({
      model: p.model,
      max_tokens: maxTokens,
      system: [{ type: "text", text: system, cache_control: { type: "ephemeral" } }],
      messages: toAnthropic(transcript),
      tools: tools.map((t, i) => ({
        name: t.name, description: t.description, input_schema: t.parameters,
        ...(i === tools.length - 1 ? { cache_control: { type: "ephemeral" } } : {})
      }))
    })
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok) throw providerError("anthropic", p.model, res.status, data?.error?.message || JSON.stringify(data).slice(0, 300));
  const text = (data.content || []).filter((b) => b.type === "text").map((b) => b.text).join("\n").trim();
  const calls = (data.content || []).filter((b) => b.type === "tool_use").map((b) => ({ id: b.id, name: b.name, args: b.input || {} }));
  return {
    text, calls,
    usage: { input: data.usage?.input_tokens || 0, output: data.usage?.output_tokens || 0, cacheRead: data.usage?.cache_read_input_tokens || 0 }
  };
}

async function callOpenAICompatible(p, { system, transcript, tools, maxTokens, signal, env = process.env }) {
  const isOpenAI = p.name === "openai";
  const useMaxTokens = p.name === "arena" ? !isOpenAI : !(isOpenAI || !p.effort);
  // Prompt-cache hint for gateway-compatible endpoints (Arena/OpenRouter-style).
  // Byte-stable system prefix + cache_control lets supported contestant models
  // reuse the cached context on follow-ups; unknown fields are ignored or
  // retried without below so a strict provider never breaks the call.
  const wantCache = p.name === "arena" && String(env.JARVIS_PROMPT_CACHE ?? "true") !== "false";
  const buildBody = (cache) => ({
    model: p.model,
    messages: toOpenAI(system, transcript),
    ...(cache ? { cache_control: { type: "ephemeral" } } : {}),
    ...(tools.length ? {
      tools: tools.map((t) => ({ type: "function", function: { name: t.name, description: t.description, parameters: t.parameters } })),
      tool_choice: "auto"
    } : {}),
    ...(useMaxTokens ? { max_tokens: maxTokens } : { max_completion_tokens: maxTokens }),
    ...(p.effort ? { reasoning_effort: p.effort } : {})
  });
  let res = await fetch(`${p.baseUrl}/chat/completions`, {
    method: "POST", redirect: "error", signal,
    headers: { "content-type": "application/json", authorization: `Bearer ${p.apiKey}` },
    body: JSON.stringify(buildBody(wantCache))
  });
  if (wantCache && (res.status === 400 || res.status === 422)) {
    const retryText = await res.clone().text().catch(() => "");
    if (/cache_control|cache/i.test(retryText)) {
      res = await fetch(`${p.baseUrl}/chat/completions`, {
        method: "POST", redirect: "error", signal,
        headers: { "content-type": "application/json", authorization: `Bearer ${p.apiKey}` },
        body: JSON.stringify(buildBody(false))
      });
    }
  }
  const data = await res.json().catch(() => ({}));
  if (!res.ok) throw providerError(p.name, p.model, res.status, data?.error?.message || JSON.stringify(data).slice(0, 300));
  const msg = data.choices?.[0]?.message || {};
  const calls = (msg.tool_calls || []).map((c, i) => {
    let args = {};
    try { args = JSON.parse(c.function?.arguments || "{}"); } catch { args = {}; }
    return { id: c.id || `call_${Date.now()}_${i}`, name: c.function?.name, args };
  });
  return {
    text: typeof msg.content === "string" ? msg.content.trim() : "",
    calls,
    usage: { input: data.usage?.prompt_tokens || 0, output: data.usage?.completion_tokens || 0, cacheRead: data.usage?.prompt_tokens_details?.cached_tokens || 0 }
  };
}

function providerError(name, model, status, message) {
  const text = String(message || "");
  const unavailable = status === 404 || status === 400 && MODEL_UNAVAILABLE_RE.test(text);
  const e = new Error(`${name} ${status}: ${text.slice(0, 240)}`);
  e.status = status;
  e.provider = name;
  e.model = model;
  e.code = unavailable ? "MODEL_UNAVAILABLE" : undefined;
  e.retryable = status === 429 || status === 408 || status >= 500 || unavailable;
  return e;
}

/**
 * One turn with automatic fallback down the configured provider list
 * (on rate-limit / outage / timeout / unavailable model, never on a
 * spending-limit refusal). Honest diagnostics list every attempt.
 */
export async function modelTurn({ system, transcript, tools = [], maxTokens = 2048, env = process.env, timeoutMs = null }) {
  const providers = configuredProviders(env);
  const cfg = agentPresetConfig(env);
  if (!providers.length) {
    const e = new Error("HARNESS_NOT_CONFIGURED");
    e.code = "HARNESS_NOT_CONFIGURED";
    throw e;
  }
  const guard = getSpendingGuard(env);
  const budgetMs = timeoutMs || cfg.timeoutMs;
  let lastError = null;
  const attempts = [];
  for (const p of providers) {
    assertExplicitRoute(p.name, p.model);
    const estimateMessages = [{ role: "system", content: system + JSON.stringify(tools) }, ...toOpenAI("", transcript).slice(1).map((m) => ({ role: m.role, content: typeof m.content === "string" ? m.content : JSON.stringify(m.content || m.tool_calls || "") }))];
    const reservation = await guard.authorize({
      messages: estimateMessages, maxTokens, task: "general",
      provider: p.name === "huggingface" ? "openai" : p.name, model: p.model, baseUrl: p.baseUrl
    });
    const signal = AbortSignal.timeout(Math.max(8_000, budgetMs - attempts.length * 1_000));
    try {
      const args = { system, transcript, tools, maxTokens: reservation.outputTokens || maxTokens, signal, env };
      const r = p.name === "anthropic" ? await callAnthropic(p, args) : await callOpenAICompatible(p, args);
      await reservation.complete(r.usage);
      return { ...r, provider: p.name, model: p.model, attempts };
    } catch (err) {
      try { await reservation.fail(err); } catch { /* keep original */ }
      attempts.push({ provider: p.name, model: p.model, status: err.status || 0, error: String(err.message || err).slice(0, 200) });
      lastError = err;
      if (!(err.retryable || err.name === "TimeoutError" || err.name === "AbortError")) {
        err.attempts = attempts;
        throw err;
      }
    }
  }
  if (lastError) lastError.attempts = attempts;
  throw lastError || new Error("All providers failed");
}
