/**
 * JARVIS X — LLM facade: config + routing + retry + tracing + budget, sab ek jagah.
 * Merged PR #13 ka ProviderRouter bhi yahan re-export hota hai.
 */
import { llmConfig, resolveModel, ModelUnavailable } from "./models.mjs";
import { callProvider } from "./providers.mjs";
import { traceCall, assertBudget, promptHash } from "./tracing.mjs";

const RETRYABLE = /429|5\d\d|timeout|abort|network|ECONN|fetch failed|overloaded/i;

async function withRetry(fn, attempts = 2) {
  let lastErr;
  for (let i = 0; i < attempts; i++) {
    try {
      return await fn();
    } catch (err) {
      lastErr = err;
      const retryable = err instanceof ModelUnavailable || RETRYABLE.test(String(err?.message || ""));
      if (!retryable || i === attempts - 1) throw err;
      await new Promise((r) => setTimeout(r, 400 * (i + 1)));
    }
  }
  throw lastErr;
}

/**
 * Normalized model completion.
 * @returns {{content:string, toolCalls:Array, usage:object, model:string, provider:string, trace:object}}
 */
export async function llmComplete({
  task = "plan",
  messages,
  tools = null,
  responseFormat = null,
  maxTokens = null,
  temperature = 0.2,
  timeoutMs = null,
  signal = null,
  store = null,
  sessionId = null,
  route = "agent"
}) {
  const cfg = llmConfig();
  if (!cfg.enabled) throw new ModelUnavailable("No LLM provider configured.");
  await assertBudget(store, cfg, new Date());
  const resolved = resolveModel(task, cfg);

  const started = Date.now();
  const hash = promptHash(JSON.stringify(messages || []).slice(0, 4000));
  let result, error;
  try {
    result = await withRetry(() =>
      callProvider({
        provider: resolved.provider,
        baseUrl: resolved.baseUrl,
        apiKey: resolved.apiKey,
        model: resolved.model,
        messages,
        tools,
        responseFormat,
        maxTokens,
        temperature,
        timeoutMs: timeoutMs || resolved.timeoutMs,
        signal
      })
    );
  } catch (err) {
    error = err;
  }
  const latencyMs = Date.now() - started;
  const trace = await traceCall({
    store,
    route,
    task,
    provider: resolved.provider,
    model: resolved.model,
    usage: result?.usage || {},
    latencyMs,
    toolCalls: result?.toolCalls || [],
    error: error?.message || null,
    promptHash: hash,
    sessionId
  });
  if (error) throw error;
  return { ...result, model: resolved.model, provider: resolved.provider, tier: resolved.tier, trace };
}

/**
 * Structured JSON output. Pehle forced-tool try karta hai, phir raw text parse.
 * @returns {{data:object, raw:string, trace:object}}
 */
export async function llmJSON({
  task = "plan",
  messages,
  schema,
  schemaName = "result",
  maxTokens = null,
  temperature = 0.1,
  store = null,
  sessionId = null,
  route = "agent"
}) {
  const tool = {
    name: schemaName,
    description: "Return the structured result.",
    parameters: schema || { type: "object", properties: {} }
  };
  const result = await llmComplete({
    task,
    messages: [
      ...messages,
      {
        role: "user",
        content:
          "Return ONLY the JSON object that matches the required schema. No prose, no markdown fences."
      }
    ],
    tools: [tool],
    responseFormat: { jsonSchema: tool.parameters, name: schemaName },
    maxTokens,
    temperature,
    store,
    sessionId,
    route
  });

  const toolData = result.toolCalls.find((c) => c.name === schemaName)?.arguments;
  if (toolData && typeof toolData === "object") {
    return { data: toolData, raw: JSON.stringify(toolData), trace: result.trace };
  }
  const parsed = parseJSON(result.content);
  if (parsed) return { data: parsed, raw: result.content, trace: result.trace };
  throw new ModelUnavailable("Model did not return valid structured JSON.");
}

export function parseJSON(text) {
  const raw = String(text || "").trim();
  if (!raw) return null;
  const fenced = raw.match(/```(?:json)?\s*([\s\S]*?)```/i);
  const candidate = fenced ? fenced[1].trim() : raw;
  try {
    return JSON.parse(candidate);
  } catch {
    const start = candidate.search(/[[{]/);
    const end = Math.max(candidate.lastIndexOf("}"), candidate.lastIndexOf("]"));
    if (start >= 0 && end > start) {
      try {
        return JSON.parse(candidate.slice(start, end + 1));
      } catch {
        return null;
      }
    }
  }
  return null;
}

export { llmConfig, resolveModel, ModelUnavailable, maskedConfig } from "./models.mjs";
export { classifyTask, suggestModelUse, planTask, isComplex } from "./router.mjs";
export { budgetStatus, spendSince } from "./tracing.mjs";

// Merged PR #13 ka multi-provider router — alag system, dono coexist karte hain.
export { ProviderRouter, getRouter, resetRouter } from "./provider-router.mjs";
export { AnthropicProvider } from "./providers/anthropic.mjs";
export { OpenAIProvider } from "./providers/openai.mjs";
export { OpenRouterProvider } from "./providers/openrouter.mjs";
export { GeminiProvider } from "./providers/gemini.mjs";
export { FableProvider } from "./providers/fable.mjs";
