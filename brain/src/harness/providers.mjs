/**
 * MARCUS Harness — native multi-turn tool calling for Anthropic, OpenAI and
 * Hugging Face (OpenAI-compatible router). Every request goes through the
 * existing fail-closed SpendingGuard before anything is sent.
 *
 * Transcript format (provider-neutral, kept by the phone between calls):
 *   { role: "user", text }
 *   { role: "assistant", text, calls: [{ id, name, args }] }
 *   { role: "tool", results: [{ id, name, output }] }
 */
import { getSpendingGuard, assertExplicitRoute } from "../llm/spending-guard.mjs";

export function configuredProviders(env = process.env) {
  const all = {
    anthropic: env.ANTHROPIC_API_KEY && env.ANTHROPIC_MODEL ? {
      name: "anthropic", apiKey: env.ANTHROPIC_API_KEY, model: env.ANTHROPIC_MODEL,
      baseUrl: (env.ANTHROPIC_BASE_URL || "https://api.anthropic.com").replace(/\/+$/, "")
    } : null,
    openai: env.OPENAI_API_KEY && env.OPENAI_MODEL ? {
      name: "openai", apiKey: env.OPENAI_API_KEY, model: env.OPENAI_MODEL,
      baseUrl: (env.OPENAI_BASE_URL || "https://api.openai.com/v1").replace(/\/+$/, "")
    } : null,
    huggingface: (env.HF_TOKEN || env.HUGGINGFACE_API_KEY) && env.HF_MODEL ? {
      name: "huggingface", apiKey: env.HF_TOKEN || env.HUGGINGFACE_API_KEY, model: env.HF_MODEL,
      baseUrl: (env.HF_BASE_URL || "https://router.huggingface.co/v1").replace(/\/+$/, "")
    } : null
  };
  const order = String(env.JARVIS_AGENT_PROVIDERS || "anthropic,openai,huggingface")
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
  if (!res.ok) throw providerError("anthropic", res.status, data?.error?.message || JSON.stringify(data).slice(0, 300));
  const text = (data.content || []).filter((b) => b.type === "text").map((b) => b.text).join("\n").trim();
  const calls = (data.content || []).filter((b) => b.type === "tool_use").map((b) => ({ id: b.id, name: b.name, args: b.input || {} }));
  return {
    text, calls,
    usage: { input: data.usage?.input_tokens || 0, output: data.usage?.output_tokens || 0, cacheRead: data.usage?.cache_read_input_tokens || 0 }
  };
}

async function callOpenAICompatible(p, { system, transcript, tools, maxTokens, signal }) {
  const isOpenAI = p.name === "openai";
  const res = await fetch(`${p.baseUrl}/chat/completions`, {
    method: "POST",
    redirect: "error",
    signal,
    headers: { "content-type": "application/json", authorization: `Bearer ${p.apiKey}` },
    body: JSON.stringify({
      model: p.model,
      messages: toOpenAI(system, transcript),
      tools: tools.map((t) => ({ type: "function", function: { name: t.name, description: t.description, parameters: t.parameters } })),
      tool_choice: "auto",
      ...(isOpenAI ? { max_completion_tokens: maxTokens } : { max_tokens: maxTokens })
    })
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok) throw providerError(p.name, res.status, data?.error?.message || JSON.stringify(data).slice(0, 300));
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

function providerError(name, status, message) {
  const e = new Error(`${name} ${status}: ${String(message).slice(0, 240)}`);
  e.status = status;
  e.provider = name;
  e.retryable = status === 429 || status === 408 || status >= 500;
  return e;
}

/**
 * One turn with automatic fallback down the configured provider list
 * (only on rate-limit / outage / timeout, never on a spending-limit refusal).
 */
export async function modelTurn({ system, transcript, tools, maxTokens = 2048, env = process.env, timeoutMs = 40_000 }) {
  const providers = configuredProviders(env);
  if (!providers.length) {
    const e = new Error("HARNESS_NOT_CONFIGURED");
    e.code = "HARNESS_NOT_CONFIGURED";
    throw e;
  }
  const guard = getSpendingGuard(env);
  let lastError = null;
  for (const p of providers) {
    assertExplicitRoute(p.name, p.model);
    const estimateMessages = [{ role: "system", content: system + JSON.stringify(tools) }, ...toOpenAI("", transcript).slice(1).map((m) => ({ role: m.role, content: typeof m.content === "string" ? m.content : JSON.stringify(m.content || m.tool_calls || "") }))];
    const reservation = await guard.authorize({
      messages: estimateMessages, maxTokens, task: "general",
      provider: p.name === "huggingface" ? "openai" : p.name, model: p.model, baseUrl: p.baseUrl
    });
    const signal = AbortSignal.timeout(timeoutMs);
    try {
      const args = { system, transcript, tools, maxTokens: reservation.outputTokens || maxTokens, signal };
      const r = p.name === "anthropic" ? await callAnthropic(p, args) : await callOpenAICompatible(p, args);
      await reservation.complete(r.usage);
      return { ...r, provider: p.name, model: p.model };
    } catch (err) {
      try { await reservation.fail(err); } catch { /* keep original */ }
      lastError = err;
      if (!(err.retryable || err.name === "TimeoutError" || err.name === "AbortError")) throw err;
    }
  }
  throw lastError || new Error("All providers failed");
}
