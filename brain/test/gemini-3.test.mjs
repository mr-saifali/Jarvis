import test from "node:test";
import assert from "node:assert/strict";
import {
  defaultThinkingLevelFor,
  geminiContents,
  geminiGenerationConfig,
  thinkingLevelsFor,
  geminiUsage,
  parseGeminiResponse
} from "../src/llm/providers/gemini-compat.mjs";
import { GeminiProvider } from "../src/llm/providers/gemini.mjs";
import { callProvider } from "../src/llm/providers.mjs";
import { planCommand } from "../src/planner.mjs";
import { executeWithToolCalling } from "../src/agent/tool-agent.mjs";
import { resetSafetyGuard } from "../src/agent/safety-guard.mjs";
import { enableRemoteRequestsForTests } from "./remote-test-helper.mjs";
import {
  MemorySpendingLedger,
  SpendingGuard,
  estimatedCostUsd,
  normalizeUsage
} from "../src/llm/spending-guard.mjs";

const restoreRemoteRequests = enableRemoteRequestsForTests();
test.after(restoreRemoteRequests);

const MODEL = "gemini-3.8-flash";
const BASE_URL = "https://generativelanguage.googleapis.com/v1beta";

function response(body, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" }
  });
}

function setEnv(t, key, value) {
  const original = process.env[key];
  if (value === undefined) delete process.env[key];
  else process.env[key] = value;
  t.after(() => {
    if (original === undefined) delete process.env[key];
    else process.env[key] = original;
  });
}

const volumeTool = {
  name: "set_volume",
  description: "Set media volume",
  parameters: {
    type: "object",
    required: ["level"],
    properties: { level: { type: "integer", minimum: 0, maximum: 100 } }
  }
};

test("Flash-Lite thinks minimally by default so chat stays fast", () => {
  const lite = "gemini-3.5-flash-lite";
  assert.deepEqual(geminiGenerationConfig({ model: lite }).thinkingConfig, { thinkingLevel: "minimal" });
  assert.deepEqual(geminiGenerationConfig({ model: lite, thinkingLevel: "MINIMAL" }).thinkingConfig, { thinkingLevel: "minimal" });
  assert.deepEqual(geminiGenerationConfig({ model: lite, thinkingLevel: "low" }).thinkingConfig, { thinkingLevel: "low" });
  assert.deepEqual(geminiGenerationConfig({ model: lite, thinkingLevel: "high" }).thinkingConfig, { thinkingLevel: "high" });
  assert.throws(() => geminiGenerationConfig({ model: lite, thinkingLevel: "maximum" }), /minimal, low, medium, high/);
  assert.equal(defaultThinkingLevelFor(lite), "minimal");
  assert.equal(defaultThinkingLevelFor(MODEL), "low");
  assert.ok(thinkingLevelsFor(lite).has("minimal"));
  assert.ok(!thinkingLevelsFor(MODEL).has("minimal"));
});

test("Gemini 3.8 request config defaults to low thinking and uses conservative local estimates", () => {
  const modern = geminiGenerationConfig({
    model: MODEL,
    temperature: 0.1,
    maxTokens: 256,
    thinkingLevel: "low",
    responseFormat: {
      jsonSchema: { type: "object", properties: { ok: { type: "boolean" } } }
    }
  });
  assert.equal(modern.temperature, undefined);
  assert.equal(modern.topP, undefined);
  assert.equal(modern.topK, undefined);
  assert.equal(modern.candidateCount, undefined);
  assert.equal(modern.maxOutputTokens, 256);
  assert.deepEqual(modern.thinkingConfig, { thinkingLevel: "low" });
  assert.equal(modern.responseMimeType, "application/json");
  assert.equal(modern.responseSchema.type, "OBJECT");
  assert.equal(modern.responseSchema.properties.ok.type, "BOOLEAN");
  assert.throws(
    () => geminiGenerationConfig({ model: MODEL, thinkingLevel: "minimal" }),
    /low, medium, high/
  );
  assert.deepEqual(
    geminiGenerationConfig({ model: MODEL }).thinkingConfig,
    { thinkingLevel: "low" }
  );
  const worstCaseEstimate = estimatedCostUsd(MODEL, { input: 16_384, output: 1_024 });
  assert.ok(Math.abs(worstCaseEstimate - 0.032256) < 1e-12);
  assert.ok(worstCaseEstimate < 0.05);
  // An unpriced model is estimated at $20/$80 and would fail that same cap.
  assert.ok(estimatedCostUsd("gemini-3.5-flash-lite", { input: 16_384, output: 1_024 }) < 0.05);

  const legacy = geminiGenerationConfig({
    model: "gemini-2.5-flash",
    temperature: 0.1,
    thinkingLevel: "low"
  });
  assert.equal(legacy.temperature, 0.1);
  assert.equal(legacy.thinkingConfig, undefined);
});

test("legacy Gemini toolUse fetches once and preserves parallel calls, signatures and responses", async (t) => {
  const ledger = new MemorySpendingLedger();
  const spendingGuard = new SpendingGuard({ env: process.env, ledger });
  const provider = new GeminiProvider({
    apiKey: "dummy-test-key",
    model: MODEL,
    baseUrl: BASE_URL,
    spendingGuard,
    env: process.env
  });
  const requests = [];
  const rawParts = [
    {
      functionCall: { id: "call-1", name: "set_volume", args: { level: 20 } },
      thoughtSignature: "signature-1"
    },
    {
      functionCall: { id: "call-2", name: "set_dnd", args: { enabled: true } }
    }
  ];
  const fetcher = t.mock.method(globalThis, "fetch", async (url, options) => {
    requests.push({ url: String(url), body: JSON.parse(options.body) });
    if (requests.length === 1) {
      return response({
        candidates: [{
          content: { role: "model", parts: rawParts },
          finishReason: "STOP"
        }],
        usageMetadata: {
          promptTokenCount: 10,
          candidatesTokenCount: 5,
          thoughtsTokenCount: 2,
          totalTokenCount: 17
        }
      });
    }
    return response({
      candidates: [{ content: { role: "model", parts: [{ text: "Done" }] }, finishReason: "STOP" }],
      usageMetadata: { promptTokenCount: 20, candidatesTokenCount: 2, totalTokenCount: 22 }
    });
  });

  const messages = [
    { role: "system", content: "Use the supplied tools." },
    { role: "user", content: "Set volume and DND." }
  ];
  const first = await provider.toolUse(messages, [volumeTool], {
    taskType: "quick_command",
    temperature: 0.2,
    maxTokens: 128
  });
  assert.equal(fetcher.mock.callCount(), 1);
  assert.equal(requests[0].body.generationConfig.temperature, undefined);
  assert.deepEqual(requests[0].body.generationConfig.thinkingConfig, { thinkingLevel: "low" });
  assert.equal(requests[0].body.generationConfig.maxOutputTokens, 128);
  assert.equal(requests[0].body.tools[0].functionDeclarations[0].parameters.type, "OBJECT");
  assert.deepEqual(first.toolCalls.map((call) => call.id), ["call-1", "call-2"]);
  assert.deepEqual(first.toolCalls[0].arguments, { level: 20 });
  assert.deepEqual(first.toolCalls[0].input, { level: 20 });
  assert.equal(first.geminiContent.parts[0].thoughtSignature, "signature-1");
  assert.equal(first.usage.output, 7);
  assert.equal(first.usage.thoughts, 2);
  assert.equal(first.usage.total_tokens, 17);
  const firstLedgerRow = (await ledger.snapshot()).requests[0];
  assert.equal(firstLedgerRow.outputTokens, 7);
  assert.equal(firstLedgerRow.totalTokens, 17);

  await provider.chat([
    ...messages,
    { role: "assistant", content: first.content, geminiContent: first.geminiContent },
    { role: "tool", tool_call_id: "call-1", tool_name: "set_volume", content: "{\"ok\":true}" },
    { role: "tool", tool_call_id: "call-2", tool_name: "set_dnd", content: "Done" }
  ], { taskType: "quick_command", temperature: 0.2, maxTokens: 128 });

  assert.equal(fetcher.mock.callCount(), 2);
  const second = requests[1].body;
  assert.equal(second.generationConfig.temperature, undefined);
  assert.deepEqual(second.contents.at(-2), {
    role: "model",
    parts: rawParts
  });
  assert.equal(second.contents.at(-1).role, "user");
  assert.equal(second.contents.at(-1).parts.length, 2);
  assert.deepEqual(second.contents.at(-1).parts[0], {
    functionResponse: {
      id: "call-1",
      name: "set_volume",
      response: { ok: true }
    }
  });
  assert.deepEqual(second.contents.at(-1).parts[1], {
    functionResponse: {
      id: "call-2",
      name: "set_dnd",
      response: { result: "Done" }
    }
  });
  assert.equal(second.contents.at(-2).parts[0].thoughtSignature, "signature-1");
  assert.equal(second.contents.at(-2).parts[1].thoughtSignature, undefined);
});

test("Gemini 3 rejects missing call IDs and incomplete function responses before tool execution", async (t) => {
  const provider = new GeminiProvider({
    apiKey: "dummy-test-key",
    model: MODEL,
    baseUrl: BASE_URL,
    env: process.env
  });
  const fetcher = t.mock.method(globalThis, "fetch", async () => response({
    candidates: [{
      content: {
        role: "model",
        parts: [{ functionCall: { name: "set_volume", args: { level: 20 } }, thoughtSignature: "sig" }]
      },
      finishReason: "STOP"
    }]
  }));
  await assert.rejects(
    provider.toolUse([{ role: "user", content: "Set volume" }], [volumeTool], { taskType: "quick_command" }),
    /missing its call id/
  );
  assert.equal(fetcher.mock.callCount(), 1);

  fetcher.mock.mockImplementation(async () => {
    throw new Error("fetch must not be called for invalid local history");
  });
  await assert.rejects(
    provider.chat([{ role: "tool", tool_name: "set_volume", content: "missing id" }], { taskType: "quick_command" }),
    /matching call id and name/
  );

  const modelTurn = {
    role: "assistant",
    geminiContent: {
      role: "model",
      parts: [{
        functionCall: { id: "call-1", name: "set_volume", args: { level: 20 } },
        thoughtSignature: "sig"
      }]
    }
  };
  await assert.rejects(
    provider.chat([
      modelTurn,
      { role: "tool", tool_call_id: "call-1", tool_name: "set_dnd", content: "wrong name" }
    ], { taskType: "quick_command" }),
    /matching call id and name/
  );
  await assert.rejects(
    provider.chat([modelTurn], { taskType: "quick_command" }),
    /function response is missing for call id\(s\): call-1/
  );
  await assert.rejects(
    provider.chat([{ role: "assistant", content: "prefilled answer" }], { taskType: "quick_command" }),
    /final prefilled model turn/
  );
  assert.equal(fetcher.mock.callCount(), 1);
});

test("raw provider facade supports Gemini 3.8 structured tool output", async (t) => {
  let request;
  const fetcher = t.mock.method(globalThis, "fetch", async (url, options) => {
    request = { url: String(url), body: JSON.parse(options.body) };
    return response({
      candidates: [{
        content: {
          role: "model",
          parts: [{
            functionCall: { id: "call-json", name: "result", args: { ok: true } },
            thoughtSignature: "json-signature"
          }]
        },
        finishReason: "STOP"
      }],
      usageMetadata: {
        promptTokenCount: 8,
        candidatesTokenCount: 3,
        thoughtsTokenCount: 4,
        totalTokenCount: 15
      }
    });
  });
  const schema = { type: "object", required: ["ok"], properties: { ok: { type: "boolean" } } };
  const result = await callProvider({
    provider: "google",
    baseUrl: BASE_URL,
    apiKey: "dummy-test-key",
    model: MODEL,
    messages: [{ role: "user", content: "Return JSON" }],
    tools: [{ name: "result", description: "Return result", parameters: schema }],
    responseFormat: { jsonSchema: schema, name: "result" },
    maxTokens: 128,
    temperature: 0.1,
    thinkingLevel: "low",
    task: "quick_command",
    env: process.env
  });
  assert.equal(fetcher.mock.callCount(), 1);
  assert.equal(request.body.generationConfig.temperature, undefined);
  assert.deepEqual(request.body.generationConfig.thinkingConfig, { thinkingLevel: "low" });
  assert.equal(request.body.generationConfig.responseSchema.type, "OBJECT");
  assert.deepEqual(result.toolCalls[0].arguments, { ok: true });
  assert.equal(result.geminiContent.parts[0].thoughtSignature, "json-signature");
  assert.equal(result.usage.output, 7);
  assert.equal(result.usage.thoughts, 4);
  assert.equal(result.usage.total_tokens, 15);
  assert.equal(result.spending.outputTokens, 7);
  assert.equal(result.spending.totalTokens, 15);
  assert.equal(result.spending.status, "completed");
});

test("Gemini thinking usage is counted once and thought summaries stay out of answers", () => {
  const raw = {
    promptTokenCount: 10,
    candidatesTokenCount: 5,
    thoughtsTokenCount: 2,
    totalTokenCount: 17
  };
  const normalized = geminiUsage(raw);
  assert.equal(normalized.output, 7);
  assert.equal(normalized.thoughts, 2);
  assert.equal(normalized.total_tokens, 17);
  assert.equal(normalizeUsage(raw).output, 7);
  assert.equal(normalizeUsage(normalized).output, 7);

  const parsed = parseGeminiResponse({
    candidates: [{
      content: {
        role: "model",
        parts: [
          { text: "internal reasoning summary", thought: true },
          { text: "visible answer" }
        ]
      },
      finishReason: "STOP"
    }]
  }, { model: MODEL });
  assert.equal(parsed.content, "visible answer");
  assert.equal(parsed.geminiContent.parts.length, 2);
  assert.equal(parsed.geminiContent.parts[0].thought, true);
});

test("Gemini streaming filters thought summaries and settles thinking usage", async (t) => {
  const ledger = new MemorySpendingLedger();
  const spendingGuard = new SpendingGuard({ env: process.env, ledger });
  const provider = new GeminiProvider({
    apiKey: "dummy-test-key",
    model: MODEL,
    baseUrl: BASE_URL,
    spendingGuard,
    env: process.env
  });
  let requestBody;
  t.mock.method(globalThis, "fetch", async (_url, options) => {
    requestBody = JSON.parse(options.body);
    const event = {
      candidates: [{
        content: {
          role: "model",
          parts: [
            { text: "internal streaming summary", thought: true },
            { text: "visible stream" }
          ]
        },
        finishReason: "STOP"
      }],
      usageMetadata: {
        promptTokenCount: 10,
        candidatesTokenCount: 5,
        thoughtsTokenCount: 2,
        totalTokenCount: 17
      }
    };
    return new Response(`data: ${JSON.stringify(event)}\n\ndata: [DONE]\n\n`, {
      status: 200,
      headers: { "Content-Type": "text/event-stream" }
    });
  });

  const chunks = [];
  for await (const chunk of provider.chatStream(
    [{ role: "user", content: "Hello" }],
    { taskType: "quick_command", thinkingLevel: "high", temperature: 0.7 }
  )) {
    chunks.push(chunk);
  }
  assert.deepEqual(chunks, ["visible stream"]);
  assert.equal(requestBody.generationConfig.temperature, undefined);
  assert.deepEqual(requestBody.generationConfig.thinkingConfig, { thinkingLevel: "high" });
  const row = (await ledger.snapshot()).requests[0];
  assert.equal(row.status, "completed");
  assert.equal(row.outputTokens, 7);
  assert.equal(row.totalTokens, 17);
});

test("managed Flash planner uses Gemini 3.8 thinking level instead of temperature", async (t) => {
  setEnv(t, "GEMINI_API_KEY", "dummy-test-key");
  setEnv(t, "GOOGLE_API_KEY", undefined);
  setEnv(t, "GEMINI_FLASH_MODEL", MODEL);
  let body;
  const fetcher = t.mock.method(globalThis, "fetch", async (_url, options) => {
    body = JSON.parse(options.body);
    return response({
      candidates: [{
        content: {
          parts: [
            { text: "internal planner summary, not JSON", thought: true },
            { text: JSON.stringify({ steps: [{ tool: "open_app", value: "Spotify" }] }) }
          ]
        },
        finishReason: "STOP"
      }]
    });
  });
  const result = await planCommand("Gaane waala hara app chala do");
  assert.equal(fetcher.mock.callCount(), 1);
  assert.equal(result.actions[0].app, "Spotify");
  assert.equal(body.generationConfig.temperature, undefined);
  assert.deepEqual(body.generationConfig.thinkingConfig, { thinkingLevel: "low" });
  assert.equal(body.generationConfig.responseMimeType, "application/json");
  assert.equal(body.generationConfig.responseSchema.type, "OBJECT");
});

test("agent loop returns Gemini model history and matching tool response on the next turn", async (t) => {
  resetSafetyGuard();
  t.after(resetSafetyGuard);
  const rawContent = {
    role: "model",
    parts: [{
      functionCall: { id: "call-1", name: "set_volume", args: { level: 20 } },
      thoughtSignature: "agent-signature"
    }]
  };
  const turns = [];
  const router = {
    getAvailableProviders: () => ["gemini"],
    toolUse: async (messages) => {
      turns.push(structuredClone(messages));
      if (turns.length === 1) {
        return {
          content: "",
          provider: "gemini",
          model: MODEL,
          usage: { total_tokens: 1 },
          toolCalls: [{ id: "call-1", name: "set_volume", arguments: { level: 20 }, input: { level: 20 } }],
          geminiContent: rawContent
        };
      }
      return { content: "Done", provider: "gemini", model: MODEL, usage: {}, toolCalls: [] };
    }
  };
  const executions = [];
  const store = {
    getDevice: async () => null,
    listDevices: async () => [],
    addLog: async () => {}
  };
  const result = await executeWithToolCalling(store, {
    goal: "Set volume to 20",
    deviceId: "phone",
    router,
    toolExecutor: async (_store, name, args) => {
      executions.push({ name, args });
      return { success: true, result: "volume set" };
    }
  });
  assert.equal(result.success, true);
  assert.equal(result.result, "Done");
  assert.deepEqual(executions, [{ name: "set_volume", args: { level: 20 } }]);
  assert.equal(turns.length, 2);
  const nextTurn = turns[1];
  assert.equal(nextTurn.at(-2).geminiContent.parts[0].thoughtSignature, "agent-signature");
  assert.equal(nextTurn.at(-1).role, "tool");
  assert.equal(nextTurn.at(-1).tool_call_id, "call-1");
  assert.equal(nextTurn.at(-1).tool_name, "set_volume");

  const contents = geminiContents(nextTurn, { model: MODEL });
  assert.equal(contents.at(-2).parts[0].thoughtSignature, "agent-signature");
  assert.deepEqual(contents.at(-1).parts[0].functionResponse, {
    id: "call-1",
    name: "set_volume",
    response: { result: "volume set" }
  });
});

test("agent loop fails closed before executing a Gemini tool call without raw history", async (t) => {
  resetSafetyGuard();
  t.after(resetSafetyGuard);
  let executions = 0;
  const router = {
    getAvailableProviders: () => ["gemini"],
    toolUse: async () => ({
      content: "",
      provider: "gemini",
      model: MODEL,
      usage: {},
      toolCalls: [{ id: "call-1", name: "set_volume", arguments: { level: 20 } }]
    })
  };
  const result = await executeWithToolCalling({
    getDevice: async () => null,
    listDevices: async () => [],
    addLog: async () => {}
  }, {
    goal: "Set volume",
    router,
    toolExecutor: async () => {
      executions++;
      return { success: true, result: "should not run" };
    }
  });
  assert.equal(result.success, false);
  assert.equal(result.error, "invalid_gemini_history");
  assert.equal(executions, 0);
});
