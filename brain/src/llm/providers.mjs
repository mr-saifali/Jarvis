/**
 * MARCUS X — Provider adapters.
 * Normalized interface: har provider se same shape milta hai.
 *   { content: string, toolCalls: [{name, arguments}], usage: {input, output, cacheRead} }
 */
import { ModelUnavailable } from "./models.mjs";
import { modelHttpError } from "./provider-errors.mjs";
import { assertExplicitRoute, getSpendingGuard } from "./spending-guard.mjs";
import {
  geminiContents,
  geminiGenerationConfig,
  geminiSystemInstruction,
  geminiTools,
  geminiUsage,
  parseGeminiResponse
} from "./providers/gemini-compat.mjs";

const json = async (res) => {
  const text = await res.text();
  if (!text) return {};
  try {
    return JSON.parse(text);
  } catch {
    return { raw: text };
  }
};

const errBody = async (res) => {
  try {
    return typeof res.text === "function" ? await res.text() : "";
  } catch {
    return "";
  }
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
  if (!res.ok) throw modelHttpError({ label: "OpenAI-compatible", status: res.status, bodyText: await errBody(res), headers: res.headers });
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
  if (!res.ok) throw modelHttpError({ label: "Anthropic", status: res.status, bodyText: await errBody(res), headers: res.headers });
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

async function fetchGoogle(url, options) {
  try {
    return await fetch(url, options);
  } catch (error) {
    const reason = String(error?.message || error).slice(0, 300);
    const timedOut = /timeout|aborted|abort/i.test(reason);
    throw new ModelUnavailable(`Google request failed: ${reason}`, {
      code: timedOut ? "PROVIDER_TIMEOUT" : "PROVIDER_UNREACHABLE"
    });
  }
}

/** Google Gemini generateContent */
async function googleGenerate({
  baseUrl,
  apiKey,
  model,
  messages,
  tools,
  responseFormat,
  maxTokens,
  temperature,
  thinkingLevel = null,
  timeoutMs,
  signal
}) {
  const systemInstruction = geminiSystemInstruction(messages);
  const geminiToolsValue = geminiTools(tools);
  const res = await fetchGoogle(
    `${baseUrl.replace(/\/+$/, "")}/models/${encodeURIComponent(model)}:generateContent`,
    {
      method: "POST",
      redirect: "error",
      signal: signal || AbortSignal.timeout(timeoutMs || 30_000),
      headers: { "Content-Type": "application/json", "x-goog-api-key": apiKey },
      body: JSON.stringify({
        ...(systemInstruction ? { systemInstruction } : {}),
        contents: geminiContents(messages, { model }),
        ...(geminiToolsValue ? { tools: geminiToolsValue } : {}),
        generationConfig: geminiGenerationConfig({
          model,
          temperature,
          maxTokens,
          thinkingLevel,
          responseFormat
        })
      })
    }
  );
  if (!res.ok) throw modelHttpError({ label: "Google", status: res.status, bodyText: await errBody(res), headers: res.headers });
  const data = await json(res);
  return {
    ...parseGeminiResponse(data, { model }),
    usage: geminiUsage(data.usageMetadata)
  };
}

const ADAPTERS = {
  openai: openAICompatible,
  "openai-compatible": openAICompatible,
  openrouter: openAICompatible,
  arena: openAICompatible,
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
  thinkingLevel = null,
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
  const normalised = messages.map((m) => {
    const content = normaliseContent(m.content, provider);
    return provider === "google" || provider === "gemini"
      ? { ...m, role: m.role, content }
      : { role: m.role, content };
  });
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
      thinkingLevel,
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
  if (!Array.isArray(content)) {
    return (provider === "google" || provider === "gemini") && content && typeof content === "object"
      ? content
      : String(content ?? "");
  }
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
