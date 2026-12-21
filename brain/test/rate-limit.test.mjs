import test from "node:test";
import assert from "node:assert/strict";
import { ModelUnavailable } from "../src/llm/models.mjs";
import { llmComplete, resetRouter } from "../src/llm/index.mjs";
import { callProvider } from "../src/llm/providers.mjs";
import { parseRetryAfterMs, modelHttpError, isRateLimited } from "../src/llm/provider-errors.mjs";
import { chat } from "../src/chat/session.mjs";
import { executeWithToolCalling } from "../src/agent/tool-agent.mjs";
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
  resetRouter();
}

function response(body, status = 200, headers = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", ...headers }
  });
}

function chatStore() {
  const sessions = new Map();
  const traces = [];
  const logs = [];
  return {
    traces,
    logs,
    searchMemories: async () => [],
    getProfiles: async () => [],
    getSettings: async () => ({}),
    addLog: async (...args) => { logs.push(args); },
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

test("HTTP 429 errors carry code, status and provider retry hints", () => {
  const headerErr = modelHttpError({
    label: "Google",
    status: 429,
    bodyText: JSON.stringify({ error: { message: "Quota exceeded", status: "RESOURCE_EXHAUSTED" } }),
    headers: new Headers({ "retry-after": "7" })
  });
  assert.ok(headerErr instanceof ModelUnavailable);
  assert.equal(headerErr.code, "RATE_LIMITED");
  assert.equal(headerErr.status, 429);
  assert.equal(headerErr.retryAfterMs, 7000);
  assert.match(headerErr.message, /^Google 429: Quota exceeded$/);
  assert.equal(isRateLimited(headerErr), true);

  const delayErr = modelHttpError({
    label: "Gemini",
    status: 429,
    bodyText: JSON.stringify({
      error: {
        message: "Resource exhausted",
        details: [{ "@type": "type.googleapis.com/google.rpc.RetryInfo", retryDelay: "3s" }]
      }
    })
  });
  assert.equal(delayErr.retryAfterMs, 3000);

  assert.equal(parseRetryAfterMs(null, JSON.stringify({ error: { details: [{ retryDelay: "9999s" }] } })), 60000);
  assert.equal(parseRetryAfterMs(), null);

  const unavailable = modelHttpError({ label: "Google", status: 503, bodyText: "overloaded" });
  assert.equal(unavailable.code, "PROVIDER_UNAVAILABLE");
  assert.equal(unavailable.status, 503);
});

test("legacy provider adapters normalise 429 failures instead of throwing raw Errors", async (t) => {
  t.mock.method(globalThis, "fetch", async () => response({ error: { message: "Rate limit" } }, 429, { "retry-after": "2" }));
  await assert.rejects(callProvider({
    provider: "google",
    baseUrl: "https://generativelanguage.googleapis.com/v1beta",
    apiKey: "dummy-test-key",
    model: "gemini-2.5-flash",
    messages: [{ role: "user", content: "hello" }]
  }), (error) => {
    assert.ok(error instanceof ModelUnavailable);
    assert.equal(error.code, "RATE_LIMITED");
    assert.equal(error.status, 429);
    assert.equal(error.retryAfterMs, 2000);
    return true;
  });
});

test("llmComplete retries a transient 429 and succeeds on the second attempt", async (t) => {
  isolateProviderEnv(t);
  process.env.GEMINI_API_KEY = "dummy-test-key";
  process.env.JARVIS_LLM_MODEL = "google:gemini-3.8-flash";
  let calls = 0;
  const fetcher = t.mock.method(globalThis, "fetch", async () => {
    calls += 1;
    if (calls === 1) {
      return response({ error: { message: "Quota exceeded" } }, 429, { "retry-after": "0" });
    }
    return response({
      candidates: [{
        content: { parts: [{ text: "Recovered answer." }] },
        finishReason: "STOP"
      }],
      usageMetadata: { promptTokenCount: 4, candidatesTokenCount: 3 }
    });
  });
  const out = await llmComplete({
    task: "chat",
    route: "chat",
    store: chatStore(),
    messages: [{ role: "user", content: "hello" }]
  });
  assert.equal(out.content, "Recovered answer.");
  assert.equal(fetcher.mock.callCount(), 2);
});

test("llmComplete skips retrying when the provider asks for a long wait", async (t) => {
  isolateProviderEnv(t);
  process.env.GEMINI_API_KEY = "dummy-test-key";
  process.env.JARVIS_LLM_MODEL = "google:gemini-3.8-flash";
  const fetcher = t.mock.method(globalThis, "fetch", async () =>
    response({ error: { message: "Quota exceeded" } }, 429, { "retry-after": "45" }));
  await assert.rejects(
    llmComplete({
      task: "chat",
      route: "chat",
      store: chatStore(),
      messages: [{ role: "user", content: "hello" }]
    }),
    (error) => error.code === "RATE_LIMITED" && error.retryAfterMs === 45000
  );
  assert.equal(fetcher.mock.callCount(), 1);
});

test("chat keeps a calm rate-limit reply while logs retain provider detail", async (t) => {
  isolateProviderEnv(t);
  process.env.GEMINI_API_KEY = "dummy-test-key";
  process.env.JARVIS_LLM_MODEL = "google:gemini-3.8-flash";
  const store = chatStore();
  t.mock.method(globalThis, "fetch", async () =>
    response({ error: { message: "Quota exceeded for quota metric" } }, 429, { "retry-after": "120" }));

  const result = await chat(store, { message: "hello" });

  assert.equal(result.modelUsed, false);
  assert.equal(result.modelErrorCode, "RATE_LIMITED");
  assert.match(result.reply, /rate limit/i);
  assert.match(result.reply, /deterministic commands/i);
  assert.doesNotMatch(result.reply, /Quota exceeded/);
  assert.match(result.modelError, /^\[RATE_LIMITED\] Google 429: Quota exceeded/);
  assert.equal(result.modelError.includes("dummy-test-key"), false);
  assert.equal(store.traces.length, 1);
  assert.match(store.traces[0].error, /Google 429/);
  assert.ok(store.logs.some((entry) => /Quota exceeded/.test(String(entry[2]))));
});

test("tool agent reports rate limits honestly instead of a fake final answer", async () => {
  const router = {
    getAvailableProviders: () => ["gemini"],
    toolUse: async () => {
      throw Object.assign(new ModelUnavailable("Google 429: Resource exhausted"), {
        code: "RATE_LIMITED",
        status: 429
      });
    }
  };
  const result = await executeWithToolCalling({
    getDevice: async () => null,
    listDevices: async () => [],
    addLog: async () => {}
  }, {
    goal: "Set volume",
    router,
    toolExecutor: async () => {
      throw new Error("must not execute");
    }
  });
  assert.equal(result.success, false);
  assert.equal(result.error, "rate_limited");
  assert.equal(result.retryable, true);
  assert.match(result.result, /rate limited/i);
  assert.match(result.steps.at(-1).content, /LLM error: Google 429/);
});
