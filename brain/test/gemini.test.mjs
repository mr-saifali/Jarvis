import test from "node:test";
import assert from "node:assert/strict";
import { llmConfig, resolveModel, ModelUnavailable } from "../src/llm/models.mjs";
import { llmJSON } from "../src/llm/index.mjs";
import { callProvider } from "../src/llm/providers.mjs";
import { ProviderRouter } from "../src/llm/provider-router.mjs";
import { chat } from "../src/chat/session.mjs";
import { enableRemoteRequestsForTests } from "./remote-test-helper.mjs";

const restoreRemoteRequests = enableRemoteRequestsForTests();
test.after(restoreRemoteRequests);

const providerEnv = (key) =>
  /^(?:ANTHROPIC|OPENAI|GEMINI|GOOGLE|META|OPENROUTER|FABLE)_/i.test(key) ||
  /^JARVIS_LLM_/i.test(key);

function isolateProviderEnv(t) {
  const original = new Map();
  for (const key of Object.keys(process.env)) {
    if (!providerEnv(key)) continue;
    original.set(key, process.env[key]);
    delete process.env[key];
  }
  t.after(() => {
    for (const key of Object.keys(process.env)) {
      if (providerEnv(key)) delete process.env[key];
    }
    for (const [key, value] of original) process.env[key] = value;
  });
}

function response(body, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" }
  });
}

function chatStore() {
  const sessions = new Map();
  const traces = [];
  return {
    traces,
    searchMemories: async () => [],
    getProfiles: async () => [],
    getSettings: async () => ({}),
    createSession: async (session) => {
      sessions.set(session.id, session);
      return session;
    },
    getSession: async (id) => sessions.get(id) || null,
    updateSession: async (id, patch) => {
      const session = { ...sessions.get(id), ...patch };
      sessions.set(id, session);
      return session;
    },
    addTrace: async (trace) => traces.push(trace)
  };
}

test("credentials alone never select implicit proprietary model tiers", () => {
  const cfg = llmConfig({
    GEMINI_API_KEY: "dummy-test-key",
    GEMINI_FLASH_MODEL: "gemini-test-flash",
    GEMINI_PRO_MODEL: "gemini-test-pro"
  });
  assert.equal(cfg.enabled, false);
  assert.deepEqual(cfg.models, {});
  assert.throws(() => resolveModel("chat", cfg), ModelUnavailable);
  assert.throws(() => resolveModel("chat", llmConfig({ GOOGLE_API_KEY: "dummy-google-key" })), ModelUnavailable);
});

test("shared and per-tier routes are explicit and have no automatic fallback", () => {
  const shared = llmConfig({
    GEMINI_API_KEY: "dummy-test-key",
    JARVIS_LLM_MODEL: "gemini:gemini-test-flash"
  });
  assert.equal(shared.enabled, true);
  assert.deepEqual(shared.models.smart, { provider: "google", model: "gemini-test-flash" });
  assert.deepEqual(shared.models.vision, { provider: "google", model: "gemini-test-flash" });
  assert.equal(resolveModel("chat", shared).apiKey, "dummy-test-key");

  const cfg = llmConfig({
    ANTHROPIC_API_KEY: "dummy-anthropic-key",
    OPENAI_API_KEY: "dummy-openai-key",
    GEMINI_API_KEY: "dummy-google-key",
    JARVIS_LLM_SMART_MODEL: "anthropic:claude-explicit",
    JARVIS_LLM_VISION_MODEL: "openai:gpt-explicit"
  });
  assert.deepEqual(cfg.models.smart, { provider: "anthropic", model: "claude-explicit" });
  assert.deepEqual(cfg.models.vision, { provider: "openai", model: "gpt-explicit" });
  assert.equal(cfg.models.fast, undefined);
  assert.equal(cfg.models.frontier, undefined);
});

test("Explicit model overrides keep fail-fast behaviour and accept the gemini alias", () => {
  const explicit = llmConfig({
    GEMINI_API_KEY: "dummy-test-key",
    JARVIS_LLM_SMART_MODEL: "anthropic:claude-explicit"
  });
  assert.throws(() => resolveModel("chat", explicit), ModelUnavailable);

  const alias = llmConfig({
    GEMINI_API_KEY: "dummy-test-key",
    JARVIS_LLM_SMART_MODEL: "gemini:gemini-explicit"
  });
  assert.equal(resolveModel("chat", alias).provider, "google");
  assert.equal(resolveModel("chat", alias).model, "gemini-explicit");
});

test("Gemini-only chat returns a mocked answer through the real chat path", async (t) => {
  isolateProviderEnv(t);
  process.env.GEMINI_API_KEY = "dummy-test-key";
  process.env.JARVIS_LLM_MODEL = "gemini:gemini-2.5-flash";
  const store = chatStore();
  let request;
  const fetcher = t.mock.method(globalThis, "fetch", async (url, options) => {
    request = { url: String(url), options };
    return response({
      candidates: [{
        content: { parts: [{ text: "Photosynthesis converts light energy into chemical energy." }] },
        finishReason: "STOP"
      }],
      usageMetadata: { promptTokenCount: 12, candidatesTokenCount: 9 }
    });
  });

  const result = await chat(store, { message: "What is photosynthesis?" });

  assert.equal(result.modelUsed, true);
  assert.equal(result.reply, "Photosynthesis converts light energy into chemical energy.");
  assert.equal(fetcher.mock.callCount(), 1);
  const url = new URL(request.url);
  assert.equal(url.pathname, "/v1beta/models/gemini-2.5-flash:generateContent");
  assert.equal(url.searchParams.has("key"), false);
  assert.equal(request.options.headers["x-goog-api-key"], "dummy-test-key");
  const body = JSON.parse(request.options.body);
  assert.equal(body.contents.at(-1).parts[0].text, "What is photosynthesis?");
  assert.ok(body.systemInstruction.parts[0].text.includes("MARCUS"));
  assert.equal(store.traces[0].provider, "google");
  assert.equal(store.traces[0].error, null);
  const session = await store.getSession(result.sessionId);
  assert.equal(session.messages.at(-1).content, result.reply);
});

test("Gemini structured output maps schemas, tools and multimodal parts", async (t) => {
  isolateProviderEnv(t);
  process.env.GEMINI_API_KEY = "dummy-test-key";
  process.env.JARVIS_LLM_MODEL = "gemini:gemini-2.5-flash";
  let body;
  t.mock.method(globalThis, "fetch", async (_url, options) => {
    body = JSON.parse(options.body);
    return response({
      candidates: [{
        content: { parts: [{ functionCall: { name: "result", args: { ok: true } } }] },
        finishReason: "STOP"
      }]
    });
  });

  const result = await llmJSON({
    task: "chat",
    messages: [{
      role: "user",
      content: [
        { type: "text", text: "Inspect this" },
        { type: "image_url", image_url: { url: "data:image/png;base64,aGVsbG8=" } }
      ]
    }],
    schema: {
      type: "object",
      required: ["ok"],
      properties: { ok: { type: "boolean" } }
    }
  });

  assert.deepEqual(result.data, { ok: true });
  assert.equal(body.generationConfig.responseMimeType, "application/json");
  assert.equal(body.generationConfig.responseSchema.type, "OBJECT");
  assert.equal(body.generationConfig.responseSchema.properties.ok.type, "BOOLEAN");
  assert.equal(body.tools[0].functionDeclarations[0].parameters.type, "OBJECT");
  assert.deepEqual(body.contents[0].parts[1], {
    inlineData: { mimeType: "image/png", data: "aGVsbG8=" }
  });
});

test("The secondary provider router accepts Google key and base URL conventions", async (t) => {
  const router = ProviderRouter.fromEnv({
    ...process.env,
    GOOGLE_API_KEY: "dummy-test-key",
    GEMINI_FLASH_MODEL: "gemini-2.5-flash",
    GOOGLE_BASE_URL: "https://generativelanguage.googleapis.com/v1beta"
  });
  assert.deepEqual(router.getAvailableProviders(), ["gemini"]);
  const provider = router.getProvider("gemini");
  assert.equal(provider.baseUrl, "https://generativelanguage.googleapis.com/v1beta/models");

  let request;
  t.mock.method(globalThis, "fetch", async (url, options) => {
    request = { url: String(url), options };
    return response({
      candidates: [{ content: { parts: [{ text: "Router answer" }] }, finishReason: "STOP" }]
    });
  });
  const result = await router.chat([{ role: "user", content: "hello" }], { taskType: "speed" });
  assert.equal(result.content, "Router answer");
  assert.equal(request.url, "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent");
  assert.equal(request.options.headers["x-goog-api-key"], "dummy-test-key");
});

test("Gemini safety blocks and empty candidates are not successful answers", async (t) => {
  const fetcher = t.mock.method(globalThis, "fetch", async () => response({
    promptFeedback: { blockReason: "SAFETY" },
    candidates: [{ finishReason: "SAFETY", content: { parts: [] } }]
  }));
  const request = {
    provider: "google",
    baseUrl: "https://generativelanguage.googleapis.com/v1beta",
    apiKey: "dummy-test-key",
    model: "gemini-2.5-flash",
    messages: [{ role: "user", content: "hello" }]
  };

  await assert.rejects(callProvider(request), (error) => {
    assert.ok(error instanceof ModelUnavailable);
    assert.match(error.message, /SAFETY/);
    return true;
  });

  fetcher.mock.mockImplementation(async () => response({
    candidates: [{ finishReason: "STOP", content: { parts: [] } }]
  }));
  await assert.rejects(callProvider(request), /empty response/i);
});

test("Gemini network failures preserve the model-unavailable fallback contract", async (t) => {
  t.mock.method(globalThis, "fetch", async () => {
    throw new TypeError("fetch failed");
  });
  await assert.rejects(callProvider({
    provider: "google",
    baseUrl: "https://generativelanguage.googleapis.com/v1beta",
    apiKey: "dummy-test-key",
    model: "gemini-2.5-flash",
    messages: [{ role: "user", content: "hello" }]
  }), (error) => {
    assert.ok(error instanceof ModelUnavailable);
    assert.match(error.message, /fetch failed/);
    return true;
  });
});

test("chat model failures persist sanitized diagnostics and traces", async (t) => {
  isolateProviderEnv(t);
  process.env.GEMINI_API_KEY = "dummy-test-key";
  process.env.JARVIS_LLM_MODEL = "google:gemini-3.8-flash";
  const store = chatStore();
  const logs = [];
  store.addLog = async (...args) => { logs.push(args); };
  t.mock.method(globalThis, "fetch", async () => response({
    error: { message: "Quota exceeded" }
  }, 429));

  const result = await chat(store, { message: "hello" });

  assert.equal(result.modelUsed, false);
  assert.match(result.modelError, /Google 429/);
  assert.match(result.modelError, /Quota exceeded/);
  assert.equal(result.modelError.includes("dummy-test-key"), false);
  assert.equal(store.traces.length, 1);
  assert.match(store.traces[0].error, /Google 429/);
  assert.equal(logs.length, 1);
  assert.match(logs[0][2], /Chat model unavailable/);
  assert.match(logs[0][2], /Quota exceeded/);
});
