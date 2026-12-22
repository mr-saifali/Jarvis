import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { ModelUnavailable } from "../src/llm/models.mjs";
import { llmComplete, resetRouter } from "../src/llm/index.mjs";
import { callProvider } from "../src/llm/providers.mjs";
import { parseRetryAfterMs, modelHttpError, isRateLimited, nextPacificMidnight } from "../src/llm/provider-errors.mjs";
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

const DAILY_QUOTA_BODY = {
  error: {
    message: "You exceeded your current quota. Quota exceeded for metric: generate_content_free_tier_requests, limit: 20, " +
      "model: gemini-3.8-flash, description: Generate content requests per day limit exceeded on Free Tier."
  }
};

function geminiEnv(t) {
  isolateProviderEnv(t);
  process.env.GEMINI_API_KEY = "dummy-test-key";
  process.env.JARVIS_LLM_MODEL = "google:gemini-3.8-flash";
}

test("llmComplete does not repeat a timed-out attempt", async (t) => {
  geminiEnv(t);
  const fetcher = t.mock.method(globalThis, "fetch", async () => {
    throw new DOMException("The operation was aborted due to timeout", "TimeoutError");
  });
  await assert.rejects(
    llmComplete({ task: "chat", store: chatStore(), messages: [{ role: "user", content: "hello" }] }),
    (error) => error.code === "PROVIDER_TIMEOUT"
  );
  assert.equal(fetcher.mock.callCount(), 1);
});

test("an exhausted daily provider quota is not retried, even with a short retry hint", async (t) => {
  geminiEnv(t);
  const fetcher = t.mock.method(globalThis, "fetch", async () => response(DAILY_QUOTA_BODY, 429, { "retry-after": "1" }));
  await assert.rejects(
    llmComplete({ task: "chat", store: chatStore(), messages: [{ role: "user", content: "hello" }] }),
    (error) => {
      assert.equal(error.code, "QUOTA_EXCEEDED");
      assert.equal(isRateLimited(error), true);
      assert.equal(error.resetAt, nextPacificMidnight());
      return true;
    }
  );
  assert.equal(fetcher.mock.callCount(), 1);
});

test("Google's daily quota reset is the next midnight Pacific, across clock changes", () => {
  const cases = [
    ["2026-12-22T03:44:00.500Z", "2026-12-22T08:00:00.000Z"], // winter
    ["2026-07-01T07:00:00.000Z", "2026-07-02T07:00:00.000Z"], // summer, exactly at a reset
    ["2027-03-14T09:30:00.000Z", "2027-03-15T07:00:00.000Z"], // 23-hour day
    ["2026-11-01T07:30:00.000Z", "2026-11-02T08:00:00.000Z"] // 25-hour day
  ];
  for (const [now, reset] of cases) {
    assert.equal(new Date(nextPacificMidnight(Date.parse(now))).toISOString(), reset);
  }
});

test("a failed chat message costs one request and names the real cause", async (t) => {
  geminiEnv(t);
  const timeout = () => { throw new DOMException("The operation was aborted due to timeout", "TimeoutError"); };
  const cases = [
    { fetch: () => response({ error: { message: "high demand" } }, 503), code: "PROVIDER_UNAVAILABLE", reply: /bahut load/ },
    { fetch: timeout, code: "PROVIDER_TIMEOUT", reply: /time par jawab nahi/ },
    { fetch: () => response(DAILY_QUOTA_BODY, 429), code: "QUOTA_EXCEEDED", reply: /daily quota .* \d{1,2} \w+, \d{1,2}:\d{2} [ap]m par reset hoga/ }
  ];
  for (const expected of cases) {
    const fetcher = t.mock.method(globalThis, "fetch", async () => expected.fetch());
    const result = await chat(chatStore(), { message: "hello" });
    assert.equal(fetcher.mock.callCount(), 1, expected.code);
    assert.equal(result.modelErrorCode, expected.code);
    assert.match(result.reply, expected.reply);
    assert.doesNotMatch(result.reply, /rate limit|ek minute/i);
    fetcher.mock.restore();
  }
});

test("MARCUS's own daily cap is reported with its reset time, not as a brief rate limit", async (t) => {
  geminiEnv(t);
  const directory = mkdtempSync(path.join(tmpdir(), "jarvis-daily-cap-"));
  const original = [process.env.JARVIS_REMOTE_REQUEST_LIMIT_DAY, process.env.JARVIS_SPENDING_LEDGER_PATH];
  t.after(() => {
    [process.env.JARVIS_REMOTE_REQUEST_LIMIT_DAY, process.env.JARVIS_SPENDING_LEDGER_PATH] = original;
    rmSync(directory, { recursive: true, force: true });
  });
  process.env.JARVIS_REMOTE_REQUEST_LIMIT_DAY = "1";
  process.env.JARVIS_SPENDING_LEDGER_PATH = path.join(directory, "ledger.json");
  const fetcher = t.mock.method(globalThis, "fetch", async () => response({
    candidates: [{ content: { parts: [{ text: "Hello." }] }, finishReason: "STOP" }],
    usageMetadata: { promptTokenCount: 4, candidatesTokenCount: 3 }
  }));

  // An unrecognised stored timezone must not break the explanation.
  const store = { ...chatStore(), getSettings: async () => ({ timezone: "Not/AZone" }) };
  assert.equal((await chat(store, { message: "hello" })).reply, "Hello.");
  const blocked = await chat(store, { message: "hello again" });

  assert.equal(fetcher.mock.callCount(), 1);
  assert.equal(blocked.modelErrorCode, "REQUEST_DAY_LIMIT");
  assert.match(blocked.reply, /MARCUS ki apni daily model limit/);
  assert.match(blocked.reply, /\d{1,2} \w+, \d{1,2}:\d{2} [ap]m ke baad/);
  assert.doesNotMatch(blocked.reply, /rate limit|ek minute/i);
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
