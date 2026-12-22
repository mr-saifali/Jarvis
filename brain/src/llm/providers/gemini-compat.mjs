import { ModelUnavailable } from "../models.mjs";

const BLOCKED_FINISH_REASONS = new Set(["SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII"]);
const GEMINI3_THINKING_LEVELS = new Set(["low", "medium", "high"]);
// Flash-Lite also accepts `minimal`, which is its own default. Chat runs on it,
// so a lower default here is the difference between a fast reply and a slow one.
const FLASH_LITE_THINKING_LEVELS = new Set(["minimal", "low", "medium", "high"]);

export function isGemini3Model(model) {
  return /^gemini-3(?:[.-])/i.test(String(model || "").trim());
}

export function isFlashLiteModel(model) {
  return /flash-lite/i.test(String(model || "").trim());
}

export function thinkingLevelsFor(model) {
  return isFlashLiteModel(model) ? FLASH_LITE_THINKING_LEVELS : GEMINI3_THINKING_LEVELS;
}

export function defaultThinkingLevelFor(model) {
  return isFlashLiteModel(model) ? "minimal" : "low";
}

export function toGeminiSchema(value) {
  if (Array.isArray(value)) return value.map(toGeminiSchema);
  if (!value || typeof value !== "object") return value;
  return Object.fromEntries(Object.entries(value).map(([key, child]) => [
    key,
    key === "type" && typeof child === "string" ? child.toUpperCase() : toGeminiSchema(child)
  ]));
}

function compatError(code, message) {
  return Object.assign(new ModelUnavailable(message), { code });
}

/**
 * Gemini 3 removes/recommends against legacy sampling controls and uses
 * thinking_level. Other Gemini models retain the previous request shape.
 */
export function geminiGenerationConfig({
  model,
  temperature,
  maxTokens = null,
  responseFormat = null,
  thinkingLevel = null
} = {}) {
  const config = {};
  if (maxTokens !== null && maxTokens !== undefined) config.maxOutputTokens = maxTokens;

  if (isGemini3Model(model)) {
    // Free-tier-friendly default: Flash-Lite thinks minimally (its own default),
    // other Gemini 3 models stay on `low`. Callers can explicitly choose another
    // supported level; invalid values still fail before fetch.
    const levels = thinkingLevelsFor(model);
    const level = thinkingLevel === null || thinkingLevel === undefined || thinkingLevel === ""
      ? defaultThinkingLevelFor(model)
      : String(thinkingLevel).trim().toLowerCase();
    if (!levels.has(level)) {
      throw compatError(
        "GEMINI_THINKING_LEVEL_INVALID",
        `${model} thinkingLevel must be one of: ${[...levels].join(", ")}. No request was sent.`
      );
    }
    config.thinkingConfig = { thinkingLevel: level };
  } else if (typeof temperature === "number") {
    config.temperature = temperature;
  }

  if (responseFormat?.jsonSchema) {
    config.responseMimeType = "application/json";
    config.responseSchema = toGeminiSchema(responseFormat.jsonSchema);
  } else if (responseFormat?.type === "json_object") {
    config.responseMimeType = "application/json";
  }
  return config;
}

function textPart(content) {
  if (typeof content === "string") return { text: content };
  try {
    return { text: JSON.stringify(content) ?? String(content) };
  } catch {
    return { text: String(content) };
  }
}

function normalizePart(part) {
  if (!part || typeof part !== "object") return textPart(part);
  if (part.type === "text" && typeof part.text === "string") return { text: part.text };
  if (part.type === "image_url") {
    const url = part.image_url?.url || "";
    const match = url.match(/^data:(image\/[a-zA-Z+.-]+);base64,(.*)$/);
    if (match) return { inlineData: { mimeType: match[1], data: match[2] } };
  }
  return part;
}

function contentParts(content) {
  if (Array.isArray(content)) return content.map(normalizePart);
  return [normalizePart(content ?? "")];
}

export function geminiSystemInstruction(messages) {
  const parts = (Array.isArray(messages) ? messages : [])
    .filter((message) => message?.role === "system")
    .flatMap((message) => contentParts(message.content));
  return parts.length > 0 ? { parts } : null;
}

function functionResponse(content) {
  if (content && typeof content === "object" && !Array.isArray(content)) return content;
  if (typeof content === "string") {
    try {
      const parsed = JSON.parse(content);
      if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) return parsed;
      return { result: parsed };
    } catch {
      return { result: content };
    }
  }
  return { result: content ?? null };
}

/**
 * Convert normalized messages without discarding Gemini's original model
 * parts. In particular, thoughtSignature fields must remain on the exact parts
 * where Gemini returned them. Consecutive tool results are grouped into one
 * user turn so parallel function responses keep their original order/count.
 */
export function geminiContents(messages, { model } = {}) {
  const gemini3 = isGemini3Model(model);
  const contents = [];
  let toolTurn = null;
  let pendingFunctionCalls = new Map();
  const flushTools = () => {
    if (gemini3 && pendingFunctionCalls.size > 0) {
      throw compatError(
        "GEMINI_FUNCTION_RESPONSE_INVALID",
        `Gemini 3 function response is missing for call id(s): ${Array.from(pendingFunctionCalls.keys()).join(", ")}. No request was sent.`
      );
    }
    if (toolTurn) contents.push(toolTurn);
    toolTurn = null;
  };

  for (const message of Array.isArray(messages) ? messages : []) {
    if (!message || message.role === "system") continue;

    if (message.geminiContent?.parts && Array.isArray(message.geminiContent.parts)) {
      flushTools();
      const role = message.geminiContent.role === "user" ? "user" : "model";
      const parts = message.geminiContent.parts;
      contents.push({ role, parts });
      pendingFunctionCalls = new Map();
      if (gemini3 && role === "model") {
        for (const part of parts) {
          const call = part?.functionCall;
          if (!call) continue;
          if (!call.id || !call.name) {
            throw compatError(
              "GEMINI_FUNCTION_CALL_INVALID",
              "Gemini 3 model history contains a function call without its call id and name. No request was sent."
            );
          }
          pendingFunctionCalls.set(call.id, call.name);
        }
      }
      continue;
    }

    if (message.role === "tool" || message.role === "function") {
      const id = message.tool_call_id ?? message.toolCallId ?? message.id ?? null;
      const name = message.tool_name ?? message.toolName ?? message.name ?? null;
      if (gemini3 && (!id || !name || pendingFunctionCalls.get(id) !== name)) {
        throw compatError(
          "GEMINI_FUNCTION_RESPONSE_INVALID",
          "Gemini 3 function responses require the matching call id and name from the preceding model turn. No request was sent."
        );
      }
      if (gemini3) pendingFunctionCalls.delete(id);
      if (!toolTurn) toolTurn = { role: "user", parts: [] };
      toolTurn.parts.push({
        functionResponse: {
          ...(id ? { id } : {}),
          ...(name ? { name } : {}),
          response: functionResponse(message.content)
        }
      });
      continue;
    }

    flushTools();
    if (gemini3 && message.role === "assistant" && Array.isArray(message.toolCalls) && message.toolCalls.length > 0) {
      throw compatError(
        "GEMINI_THOUGHT_SIGNATURE_REQUIRED",
        "Gemini 3 tool history requires the original model parts and thought signatures. No request was sent."
      );
    }
    contents.push({
      role: message.role === "assistant" ? "model" : "user",
      parts: contentParts(message.content)
    });
  }
  flushTools();
  if (gemini3 && contents.at(-1)?.role === "model") {
    throw compatError(
      "GEMINI_PREFILLED_MODEL_TURN_UNSUPPORTED",
      "Gemini 3.8 does not support a final prefilled model turn. End the request with a user or function-response turn. No request was sent."
    );
  }
  return contents;
}

export function geminiTools(tools) {
  if (!Array.isArray(tools) || tools.length === 0) return null;
  return [{
    functionDeclarations: tools.map((tool) => ({
      name: tool.name,
      description: tool.description,
      parameters: toGeminiSchema(tool.parameters || { type: "object", properties: {} })
    }))
  }];
}

export function parseGeminiResponse(data, { model } = {}) {
  const candidate = data?.candidates?.[0];
  const finishReason = candidate?.finishReason;
  const blockReason = data?.promptFeedback?.blockReason ||
    (BLOCKED_FINISH_REASONS.has(finishReason) ? finishReason : null);
  if (blockReason) {
    throw new ModelUnavailable(`Google response blocked (${String(blockReason).slice(0, 120)}).`);
  }

  const parts = candidate?.content?.parts || [];
  const content = parts
    .filter((part) => typeof part?.text === "string" && part.thought !== true)
    .map((part) => part.text)
    .join("");
  const toolCalls = parts.filter((part) => part?.functionCall).map((part, index) => {
    const call = part.functionCall;
    const id = call.id || call.callId || null;
    if (isGemini3Model(model) && !id) {
      throw new ModelUnavailable("Gemini 3 function call is missing its call id; no tool was executed.");
    }
    if (!call.name) throw new ModelUnavailable("Gemini function call is missing its tool name; no tool was executed.");
    const args = call.args && typeof call.args === "object" ? call.args : {};
    return {
      id: id || `call_${index}`,
      name: call.name,
      arguments: args,
      input: args
    };
  });

  if (!content.trim() && toolCalls.length === 0) {
    throw new ModelUnavailable(
      `Google ${model} returned an empty response${finishReason ? ` (${finishReason})` : ""}.`
    );
  }

  return {
    content,
    toolCalls,
    geminiContent: candidate?.content ? {
      role: candidate.content.role || "model",
      parts: candidate.content.parts || []
    } : null,
    finishReason
  };
}

export function geminiUsage(usage = {}) {
  const value = usage && typeof usage === "object" ? usage : {};
  const input = Number(value.promptTokenCount || value.input_tokens || value.input || 0);
  const candidateOutput = Number(value.candidatesTokenCount || value.output_tokens || value.output || 0);
  const thoughts = Number(value.thoughtsTokenCount ?? value.thoughts ?? 0);
  // Thought tokens are billable output too. Remove the raw thoughts field from
  // this normalized object so passing it back through normalizeUsage cannot
  // count the same tokens twice.
  const remaining = { ...value };
  delete remaining.thoughtsTokenCount;
  const output = candidateOutput + thoughts;
  const total = Number(value.totalTokenCount || value.total_tokens || input + output);
  const cacheRead = Number(value.cachedContentTokenCount || value.cacheRead || 0);
  return { ...remaining, input, output, thoughts, cacheRead, total_tokens: total };
}
