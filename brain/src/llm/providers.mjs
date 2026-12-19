/**
 * MARCUS X — Provider adapters.
 * Normalized interface: har provider se same shape milta hai.
 *   { content: string, toolCalls: [{name, arguments}], usage: {input, output, cacheRead} }
 */
import { ModelUnavailable } from "./models.mjs";
import { assertExplicitRoute, getSpendingGuard } from "./spending-guard.mjs";

const json = async (res) => {
  const text = await res.text();
  if (!text) return {};
  try {
    return JSON.parse(text);
  } catch {
    return { raw: text };
  }
};

const errMessage = async (res) => {
  const data = await json(res).catch(() => ({}));
  return data?.error?.message || data?.message || data?.raw || `HTTP ${res.status}`;
};

function normaliseToolCalls(raw) {
  return (raw || []).map((call, i) => {
    let args = call.arguments ?? call.function?.arguments;
    if (typeof args === "string") {
      try {
        args = JSON.parse(args || "{}");
      } catch {
        args = {};
      }
    }
    return { name: call.name || call.function?.name || `tool_${i}`, arguments: args || {} };
  });
}

/** OpenAI Chat Completions (OpenAI, OpenRouter, Groq, Together, Meta, ...) */
async function openAICompatible({ baseUrl, apiKey, model, messages, tools, responseFormat, maxTokens, temperature, timeoutMs, signal }) {
  const res = await fetch(`${baseUrl.replace(/\/+$/, "")}/chat/completions`, {
    method: "POST",
    redirect: "error",
    signal: signal || AbortSignal.timeout(timeoutMs || 30_000),
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${apiKey}`
    },
    body: JSON.stringify({
      model,
      messages,
      ...(tools?.length ? { tools, tool_choice: "auto" } : {}),
      ...(responseFormat?.jsonSchema
        ? { response_format: { type: "json_schema", json_schema: { name: responseFormat.name || "result", schema: responseFormat.jsonSchema } } }
        : responseFormat?.type === "json_object"
          ? { response_format: { type: "json_object" } }
          : {}),
      ...(maxTokens ? { max_tokens: maxTokens } : {}),
      ...(typeof temperature === "number" ? { temperature } : {})
    })
  });
  if (!res.ok) throw new ModelUnavailable(`OpenAI-compatible ${res.status}: ${await errMessage(res)}`);
  const data = await json(res);
  const msg = data.choices?.[0]?.message || {};
  return {
    content: typeof msg.content === "string" ? msg.content : "",
    toolCalls: normaliseToolCalls(msg.tool_calls),
    usage: {
      input: data.usage?.prompt_tokens || 0,
      output: data.usage?.completion_tokens || 0,
      cacheRead: data.usage?.prompt_tokens_details?.cached_tokens || 0
    }
  };
}

/** Anthropic Messages API */
async function anthropicMessages({ baseUrl, apiKey, model, messages, tools, responseFormat, maxTokens, temperature, timeoutMs, signal }) {
  const system = messages.filter((m) => m.role === "system").map((m) => m.content).join("\n\n");
  const contents = messages
    .filter((m) => m.role !== "system")
    .map((m) => ({ role: m.role === "assistant" ? "assistant" : "user", content: m.content }));

  const res = await fetch(`${baseUrl.replace(/\/+$/, "")}/v1/messages`, {
    method: "POST",
    redirect: "error",
    signal: signal || AbortSignal.timeout(timeoutMs || 30_000),
    headers: {
      "Content-Type": "application/json",
      "x-api-key": apiKey,
      "anthropic-version": "2023-06-01"
    },
    body: JSON.stringify({
      model,
      max_tokens: maxTokens || 4096,
      ...(system ? { system } : {}),
      messages: contents,
      ...(tools?.length
        ? {
            tools: tools.map((t) => ({
              name: t.name,
              description: t.description,
              input_schema: t.parameters || { type: "object", properties: {} }
            }))
          }
        : {}),
      ...(typeof temperature === "number" ? { temperature } : {})
    })
  });
  if (!res.ok) throw new ModelUnavailable(`Anthropic ${res.status}: ${await errMessage(res)}`);
  const data = await json(res);
  const blocks = data.content || [];
  const text = blocks.filter((b) => b.type === "text").map((b) => b.text).join("");
  const toolCalls = blocks
    .filter((b) => b.type === "tool_use")
    .map((b) => ({ name: b.name, arguments: b.input || {} }));
  if (!toolCalls.length && responseFormat?.jsonSchema && text) {
    // Model ignored tool schema and answered with JSON text; keep it for the caller.
  }
  return {
    content: text,
    toolCalls,
    usage: {
      input: data.usage?.input_tokens || 0,
      output: data.usage?.output_tokens || 0,
      cacheRead: data.usage?.cache_read_input_tokens || 0
    }
  };
}

function toGeminiSchema(value) {
  if (Array.isArray(value)) return value.map(toGeminiSchema);
  if (!value || typeof value !== "object") return value;
  return Object.fromEntries(Object.entries(value).map(([key, child]) => [
    key,
    key === "type" && typeof child === "string" ? child.toUpperCase() : toGeminiSchema(child)
  ]));
}

const BLOCKED_FINISH_REASONS = new Set(["SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII"]);

async function fetchGoogle(url, options) {
  try {
    return await fetch(url, options);
  } catch (error) {
    const reason = String(error?.message || error).slice(0, 300);
    throw new ModelUnavailable(`Google request failed: ${reason}`);
  }
}

/** Google Gemini generateContent */
async function googleGenerate({ baseUrl, apiKey, model, messages, tools, responseFormat, maxTokens, temperature, timeoutMs, signal }) {
  const system = messages.filter((m) => m.role === "system").map((m) => m.content).join("\n\n");
  const contents = messages
    .filter((m) => m.role !== "system")
    .map((m) => ({
      role: m.role === "assistant" ? "model" : "user",
      parts: Array.isArray(m.content)
        ? m.content
        : [{ text: typeof m.content === "string" ? m.content : JSON.stringify(m.content) }]
    }));

  const res = await fetchGoogle(
    `${baseUrl.replace(/\/+$/, "")}/models/${encodeURIComponent(model)}:generateContent`,
    {
      method: "POST",
      redirect: "error",
      signal: signal || AbortSignal.timeout(timeoutMs || 30_000),
      headers: { "Content-Type": "application/json", "x-goog-api-key": apiKey },
      body: JSON.stringify({
        ...(system ? { systemInstruction: { parts: [{ text: system }] } } : {}),
        contents,
        ...(tools?.length
          ? {
              tools: [
                {
                  functionDeclarations: tools.map((t) => ({
                    name: t.name,
                    description: t.description,
                    parameters: toGeminiSchema(t.parameters || { type: "OBJECT", properties: {} })
                  }))
                }
              ]
            }
          : {}),
        generationConfig: {
          ...(maxTokens ? { maxOutputTokens: maxTokens } : {}),
          ...(typeof temperature === "number" ? { temperature } : {}),
          ...(responseFormat?.jsonSchema
            ? {
                responseMimeType: "application/json",
                responseSchema: toGeminiSchema(responseFormat.jsonSchema)
              }
            : responseFormat?.type === "json_object"
              ? { responseMimeType: "application/json" }
              : {})
        }
      })
    }
  );
  if (!res.ok) throw new ModelUnavailable(`Google ${res.status}: ${await errMessage(res)}`);
  const data = await json(res);
  const candidate = data.candidates?.[0];
  const finishReason = candidate?.finishReason;
  const blockReason = data.promptFeedback?.blockReason ||
    (BLOCKED_FINISH_REASONS.has(finishReason) ? finishReason : null);
  if (blockReason) {
    throw new ModelUnavailable(`Google response blocked (${String(blockReason).slice(0, 120)}).`);
  }

  const parts = candidate?.content?.parts || [];
  const text = parts.filter((p) => p.text).map((p) => p.text).join("");
  const toolCalls = parts
    .filter((p) => p.functionCall)
    .map((p) => ({ name: p.functionCall.name, arguments: p.functionCall.args || {} }));
  if (!text.trim() && toolCalls.length === 0) {
    throw new ModelUnavailable(
      `Google ${model} returned an empty response${finishReason ? ` (${finishReason})` : ""}.`
    );
  }
  return {
    content: text,
    toolCalls,
    usage: {
      input: data.usageMetadata?.promptTokenCount || 0,
      output: data.usageMetadata?.candidatesTokenCount || 0,
      cacheRead: data.usageMetadata?.cachedContentTokenCount || 0
    }
  };
}

const ADAPTERS = {
  openai: openAICompatible,
  "openai-compatible": openAICompatible,
  openrouter: openAICompatible,
  fable: openAICompatible,
  meta: openAICompatible,
  anthropic: anthropicMessages,
  google: googleGenerate,
  gemini: googleGenerate
};

/**
 * Normalized completion. `messages` me content string ya OpenAI-style content blocks
 * ho sakta hai; provider ke hisaab se convert kiya jata hai.
 */
export async function callProvider({
  provider,
  baseUrl,
  apiKey,
  model,
  messages,
  tools,
  responseFormat,
  maxTokens,
  temperature,
  timeoutMs,
  signal,
  task = "general",
  spendingGuard = null,
  env = process.env
}) {
  assertExplicitRoute(provider, model);
  if (typeof baseUrl !== "string" || !baseUrl.trim()) {
    throw new ModelUnavailable("An explicit provider base URL is required. No request was sent.");
  }
  const adapter = ADAPTERS[provider];
  if (!adapter) {
    throw new ModelUnavailable(`Unsupported explicit provider "${provider}". No request was sent.`);
  }
  // Authorize before constructing/sending the request. The adapter receives
  // the authorized output limit, not an unbounded caller/provider default.
  const guard = spendingGuard || getSpendingGuard(env);
  const reservation = await guard.authorize({
    messages,
    maxTokens,
    task,
    provider,
    model,
    baseUrl
  });
  const normalised = messages.map((m) => ({ role: m.role, content: normaliseContent(m.content, provider) }));
  try {
    const result = await adapter({
      provider,
      baseUrl,
      apiKey,
      model,
      messages: normalised,
      tools,
      responseFormat,
      maxTokens: reservation.outputTokens,
      temperature,
      timeoutMs,
      signal
    });
    const spending = await reservation.complete(result.usage);
    return { ...result, spending };
  } catch (error) {
    // Preserve the provider error if ledger settlement itself is unavailable;
    // the reservation remains fail-closed for subsequent requests.
    try { await reservation.fail(error); } catch { /* original error is more useful */ }
    throw error;
  }
}

function normaliseContent(content, provider) {
  if (typeof content === "string") return content;
  if (!Array.isArray(content)) return String(content ?? "");
  // OpenAI blocks -> provider-specific blocks.
  if (provider === "anthropic") {
    return content.map((b) => {
      if (b.type === "text") return { type: "text", text: b.text };
      if (b.type === "image_url") {
        const url = b.image_url?.url || "";
        const match = url.match(/^data:(image\/[a-zA-Z+.-]+);base64,(.*)$/);
        if (match) {
          return { type: "image", source: { type: "base64", media_type: match[1], data: match[2] } };
        }
        return { type: "image", source: { type: "url", url } };
      }
      return { type: "text", text: JSON.stringify(b) };
    });
  }
  if (provider === "google" || provider === "gemini") {
    return content.map((b) => {
      if (b.type === "text") return { text: b.text };
      if (b.type === "image_url") {
        const url = b.image_url?.url || "";
        const match = url.match(/^data:(image\/[a-zA-Z+.-]+);base64,(.*)$/);
        if (match) return { inlineData: { mimeType: match[1], data: match[2] } };
      }
      return { text: JSON.stringify(b) };
    });
  }
  return content;
}
