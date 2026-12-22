import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { callProvider } from "../src/llm/providers.mjs";
import { llmConfig, resolveModel, maskedConfig } from "../src/llm/models.mjs";
import { OpenAIProvider } from "../src/llm/providers/openai.mjs";
import { ProviderRouter } from "../src/llm/provider-router.mjs";
import { planCommand } from "../src/planner.mjs";
import {
  JsonSpendingLedger,
  MemorySpendingLedger,
  SpendingGuard,
  SpendingLimitError,
  estimatedCostUsd,
  isLoopbackModelUrl,
  clearSpendingGuardCacheForTests,
  getSpendingGuard,
  guardedFetch,
  estimateInputTokens
} from "../src/llm/spending-guard.mjs";

function env(overrides = {}) {
  return {
    JARVIS_REMOTE_LLM_ENABLED: "true",
    JARVIS_REMOTE_REQUEST_LIMIT_DAY: "100",
    JARVIS_REMOTE_REQUEST_LIMIT_MONTH: "1000",
    JARVIS_REMOTE_TOKEN_LIMIT_DAY: "250000",
    JARVIS_REMOTE_TOKEN_LIMIT_MONTH: "2000000",
    JARVIS_REMOTE_USD_LIMIT_REQUEST: "5",
    JARVIS_REMOTE_USD_LIMIT_DAY: "25",
    JARVIS_REMOTE_USD_LIMIT_MONTH: "100",
    JARVIS_REMOTE_MAX_INPUT_TOKENS: "32768",
    JARVIS_REMOTE_MAX_OUTPUT_TOKENS: "4096",
    JARVIS_REMOTE_VISION_ENABLED: "false",
    JARVIS_REMOTE_FRONTIER_ENABLED: "false",
    JARVIS_SPENDING_EMERGENCY_STOP: "false",
    ...overrides
  };
}

function guard(overrides = {}, ledger = new MemorySpendingLedger()) {
  const environment = env(overrides);
  return { environment, guard: new SpendingGuard({ env: environment, ledger, now: () => 1_800_000_000_000 }) };
}

function request(overrides = {}) {
  return {
    provider: "openai",
    baseUrl: "https://api.openai.com/v1",
    apiKey: "test-key",
    model: "gpt-4o-mini",
    messages: [{ role: "user", content: "hello" }],
    maxTokens: 32,
    task: "quick_command",
    ...overrides
  };
}

function response(usage = { prompt_tokens: 4, completion_tokens: 3 }) {
  return new Response(JSON.stringify({
    choices: [{ message: { content: "ok" } }],
    usage
  }), { status: 200, headers: { "Content-Type": "application/json" } });
}

function geminiResponse() {
  return new Response(JSON.stringify({
    candidates: [{ content: { role: "model", parts: [{ text: "ok" }] }, finishReason: "STOP" }],
    usageMetadata: { promptTokenCount: 4, candidatesTokenCount: 3, totalTokenCount: 7 }
  }), { status: 200, headers: { "Content-Type": "application/json" } });
}

test("remote calls are default-deny before fetch", async (t) => {
  const { guard: spendingGuard, environment } = guard({ JARVIS_REMOTE_LLM_ENABLED: "false" });
  const fetcher = t.mock.method(globalThis, "fetch", async () => response());
  await assert.rejects(
    callProvider({ ...request(), spendingGuard, env: environment }),
    (error) => error instanceof SpendingLimitError && error.code === "REMOTE_LLM_DISABLED"
  );
  assert.equal(fetcher.mock.callCount(), 0);
});

test("explicit opt-in still requires every hard budget", async (t) => {
  const { guard: spendingGuard, environment } = guard({ JARVIS_REMOTE_REQUEST_LIMIT_DAY: "0" });
  const fetcher = t.mock.method(globalThis, "fetch", async () => response());
  await assert.rejects(
    callProvider({ ...request(), spendingGuard, env: environment }),
    (error) => error.code === "REMOTE_BUDGET_NOT_CONFIGURED"
  );
  assert.equal(fetcher.mock.callCount(), 0);
});

test("authorized calls cap tokens and record reported usage", async (t) => {
  const { guard: spendingGuard, environment } = guard();
  let body;
  t.mock.method(globalThis, "fetch", async (_url, options) => {
    body = JSON.parse(options.body);
    return response({ prompt_tokens: 4, completion_tokens: 3 });
  });
  const result = await callProvider({
    ...request({ maxTokens: 4096 }),
    spendingGuard,
    env: environment
  });
  assert.equal(result.content, "ok");
  assert.equal(body.max_tokens, 512, "quick commands use the fast-task output cap");
  assert.equal(result.spending.usageReported, true);
  assert.equal(result.spending.inputTokens, 4);
  assert.equal(result.spending.outputTokens, 3);
  const status = await spendingGuard.status();
  assert.equal(status.requestsDaily, 1);
  assert.equal(status.emergencyStop, false);
});

test("request and token reservations block excess work before network", async () => {
  const { guard: spendingGuard } = guard({
    JARVIS_REMOTE_REQUEST_LIMIT_DAY: "1",
    JARVIS_REMOTE_REQUEST_LIMIT_MONTH: "1"
  });
  const first = await spendingGuard.authorize(request());
  await first.complete({ input: 2, output: 2 });
  await assert.rejects(spendingGuard.authorize(request()), (error) => error.code === "REQUEST_DAY_LIMIT");

  const tokenLimited = guard({
    JARVIS_REMOTE_TOKEN_LIMIT_DAY: "10",
    JARVIS_REMOTE_TOKEN_LIMIT_MONTH: "10"
  }).guard;
  const reservation = await tokenLimited.authorize(request({ maxTokens: 4 }));
  await reservation.complete({ input: 8, output: 8 });
  await assert.rejects(tokenLimited.authorize(request({ maxTokens: 1 })), (error) =>
    ["TOKEN_DAY_LIMIT", "SPENDING_EMERGENCY_STOP"].includes(error.code)
  );
});

test("an exhausted rolling limit reports when a request will fit again", async () => {
  const HOUR = 60 * 60 * 1000;
  const start = 1_800_000_000_000;
  let now = start;
  const clocked = (overrides) => new SpendingGuard({
    env: env(overrides), ledger: new MemorySpendingLedger(), now: () => now
  });
  const spend = async (spendingGuard) => (await spendingGuard.authorize(request())).complete({ input: 1, output: 1 });
  const denial = (promise) => promise.then(() => assert.fail("expected a denial"), (error) => error);

  const byRequests = clocked({ JARVIS_REMOTE_REQUEST_LIMIT_DAY: "2" });
  await spend(byRequests);
  now = start + HOUR;
  await spend(byRequests);
  now = start + 2 * HOUR;
  const requestLimit = await denial(byRequests.authorize(request()));
  assert.equal(requestLimit.code, "REQUEST_DAY_LIMIT");
  assert.equal(requestLimit.resetAt, start + 24 * HOUR + 1);
  now = requestLimit.resetAt - 1;
  assert.equal((await denial(byRequests.authorize(request()))).code, "REQUEST_DAY_LIMIT");
  now = requestLimit.resetAt;
  await spend(byRequests);

  // Each request reserves 35 tokens, so a 90-token request needs both to expire.
  now = start;
  const byTokens = clocked({ JARVIS_REMOTE_TOKEN_LIMIT_DAY: "100" });
  await spend(byTokens);
  now = start + HOUR;
  await spend(byTokens);
  const tokenLimit = await denial(byTokens.authorize(request({ maxTokens: 87 })));
  assert.equal(tokenLimit.code, "TOKEN_DAY_LIMIT");
  assert.equal(tokenLimit.resetAt, start + 25 * HOUR + 1);

  const oversized = await denial(byTokens.authorize(request({ maxTokens: 200 })));
  assert.equal(oversized.code, "TOKEN_DAY_LIMIT");
  assert.equal(oversized.resetAt, undefined, "waiting cannot help a request that is over the limit alone");
});

test("concurrent reservations cannot oversubscribe a file-backed request budget", async (t) => {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), "jarvis-spending-concurrency-"));
  t.after(() => fs.rmSync(directory, { recursive: true, force: true }));
  const ledgerPath = path.join(directory, "ledger.json");
  const { guard: spendingGuard } = guard({
    JARVIS_REMOTE_REQUEST_LIMIT_DAY: "3",
    JARVIS_REMOTE_REQUEST_LIMIT_MONTH: "3"
  }, new JsonSpendingLedger(ledgerPath));
  const results = await Promise.allSettled(Array.from({ length: 12 }, () => spendingGuard.authorize(request())));
  const accepted = results.filter((result) => result.status === "fulfilled");
  assert.equal(accepted.length, 3);
  assert.equal(results.filter((result) => result.status === "rejected").length, 9);
  await Promise.all(accepted.map((result) => result.value.complete({ input: 1, output: 1 })));
  const status = await spendingGuard.status();
  assert.equal(status.requestsDaily, 3);
});

test("emergency stop persists across guard instances and requires explicit resume", async (t) => {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), "jarvis-spending-stop-"));
  t.after(() => fs.rmSync(directory, { recursive: true, force: true }));
  const ledgerPath = path.join(directory, "ledger.json");
  const first = guard({}, new JsonSpendingLedger(ledgerPath)).guard;
  await first.setEmergencyStop(true, "test stop");
  const second = guard({}, new JsonSpendingLedger(ledgerPath)).guard;
  await assert.rejects(second.authorize(request()), (error) => error.code === "SPENDING_EMERGENCY_STOP");
  await second.setEmergencyStop(false, "test resume");
  const reservation = await second.authorize(request());
  await reservation.complete({ input: 1, output: 1 });
  assert.equal((await second.status()).emergencyStop, false);
});

test("vision and frontier routes need separate opt-in", async () => {
  const { guard: spendingGuard } = guard();
  await assert.rejects(spendingGuard.authorize(request({
    task: "vision",
    messages: [{ role: "user", content: [{ type: "image_url", image_url: { url: "data:image/png;base64,AA==" } }] }]
  })), (error) => error.code === "VISION_DISABLED");
  await assert.rejects(spendingGuard.authorize(request({ task: "complex_planning" })), (error) =>
    error.code === "FRONTIER_DISABLED"
  );
});

test("loopback inference is local and does not consume remote USD budget", async (t) => {
  assert.equal(isLoopbackModelUrl("http://127.0.0.1:11434/v1"), true);
  assert.equal(isLoopbackModelUrl("https://api.openai.com/v1"), false);
  const { guard: spendingGuard, environment } = guard({ JARVIS_REMOTE_LLM_ENABLED: "false" });
  t.mock.method(globalThis, "fetch", async () => response({ prompt_tokens: 2, completion_tokens: 1 }));
  const result = await callProvider({
    ...request({ baseUrl: "http://127.0.0.1:11434/v1", model: "local-qwen" }),
    spendingGuard,
    env: environment
  });
  assert.equal(result.spending.local, true);
  assert.equal(result.spending.accountingUsd, 0);
  assert.equal((await spendingGuard.status()).spentDaily, 0);
});

test("legacy provider adapters also pass through the guard", async (t) => {
  const { guard: spendingGuard, environment } = guard({ JARVIS_REMOTE_LLM_ENABLED: "false" });
  const provider = new OpenAIProvider({
    apiKey: "test-key",
    model: "gpt-4o-mini",
    spendingGuard,
    env: environment
  });
  const fetcher = t.mock.method(globalThis, "fetch", async () => response());
  await assert.rejects(provider.chat([{ role: "user", content: "hello" }]), (error) =>
    error.code === "REMOTE_LLM_DISABLED"
  );
  assert.equal(fetcher.mock.callCount(), 0);
});

test("unknown model prices are conservatively estimated, never free", () => {
  assert.ok(estimatedCostUsd("not-in-the-price-table", { input: 1000, output: 1000 }) > 0);
});

test("router has no arbitrary fallback and honors an explicit preference", async (t) => {
  const { guard: spendingGuard, environment } = guard();
  const router = new ProviderRouter({
    openai: { apiKey: "test", model: "gpt-4o-mini", baseUrl: "https://api.openai.com/v1/chat/completions" },
    gemini: { apiKey: "test", model: "gemini-test-flash", baseUrl: "https://generativelanguage.googleapis.com/v1beta/models" }
  }, { env: environment, spendingGuard });
  const fetcher = t.mock.method(globalThis, "fetch", async (url) =>
    String(url).includes("generativelanguage") ? geminiResponse() : response()
  );
  await assert.rejects(
    router.chat([{ role: "user", content: "hello" }], { taskType: "complex_planning" }),
    (error) => error.code === "NO_ELIGIBLE_PROVIDER"
  );
  assert.equal(fetcher.mock.callCount(), 0);

  const result = await router.chat([{ role: "user", content: "hello" }], {
    taskType: "general",
    preferProvider: "gemini",
    maxTokens: 16
  });
  assert.equal(result.routedFrom, "gemini");
  assert.equal(fetcher.mock.callCount(), 1);

  const defaulted = new ProviderRouter({
    defaultProvider: "gemini",
    openai: { apiKey: "test", model: "gpt-4o-mini", baseUrl: "https://api.openai.com/v1/chat/completions" },
    gemini: { apiKey: "test", model: "gemini-test-flash", baseUrl: "https://generativelanguage.googleapis.com/v1beta/models" }
  }, { env: environment, spendingGuard });
  assert.equal(defaulted.selectProvider("general").name, "gemini");
});

test("managed planner cannot use an implicit model or bypass remote denial", async (t) => {
  const original = { ...process.env };
  try {
    for (const key of Object.keys(process.env)) {
      if (/^(?:GEMINI|GOOGLE|JARVIS_REMOTE|JARVIS_SPENDING|JARVIS_BUDGET)/.test(key)) delete process.env[key];
    }
    process.env.GEMINI_API_KEY = "test-only";
    const fetcher = t.mock.method(globalThis, "fetch", async () => response());
    const deterministic = await planCommand("Gaane waala hara app chala do");
    assert.equal(deterministic.kind, "command");
    assert.equal(fetcher.mock.callCount(), 0, "missing explicit model cannot call a provider");

    process.env.GEMINI_FLASH_MODEL = "gemini-test-flash";
    await assert.rejects(planCommand("Gaane waala hara app chala do"), (error) =>
      error.code === "REMOTE_LLM_DISABLED" || error.code === "REMOTE_BUDGET_NOT_CONFIGURED"
    );
    assert.equal(fetcher.mock.callCount(), 0);
  } finally {
    for (const key of Object.keys(process.env)) if (!(key in original)) delete process.env[key];
    Object.assign(process.env, original);
    clearSpendingGuardCacheForTests();
  }
});

test("Gemini parts and system instructions count toward input limits", () => {
  const messages = [{ role: "user", content: "", parts: [{ text: "x".repeat(400) }] }];
  assert.ok(estimateInputTokens(messages) >= 100);
  const { guard: spendingGuard } = guard({ JARVIS_REMOTE_MAX_INPUT_TOKENS: "10" });
  return assert.rejects(spendingGuard.authorize(request({ messages })), (error) =>
    error.code === "INPUT_TOKEN_LIMIT"
  );
});

test("guard cache isolates different env objects even with one ledger path", async (t) => {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), "jarvis-guard-cache-"));
  t.after(() => {
    clearSpendingGuardCacheForTests();
    fs.rmSync(directory, { recursive: true, force: true });
  });
  const ledgerPath = path.join(directory, "ledger.json");
  const disabled = env({ JARVIS_REMOTE_LLM_ENABLED: "false", JARVIS_SPENDING_LEDGER_PATH: ledgerPath });
  const enabled = env({ JARVIS_SPENDING_LEDGER_PATH: ledgerPath });
  const first = getSpendingGuard(disabled);
  const second = getSpendingGuard(enabled);
  assert.notEqual(first, second);
  assert.equal((await first.status()).remoteEnabled, false);
  assert.equal((await second.status()).remoteEnabled, true);
});

test("malformed raw model bodies fail closed before fetch", async (t) => {
  const { environment } = guard();
  const fetcher = t.mock.method(globalThis, "fetch", async () => response());
  await assert.rejects(
    guardedFetch("https://api.openai.com/v1/chat/completions", { method: "POST", body: "not-json" }, { env: environment }),
    (error) => error.code === "INVALID_MODEL_REQUEST"
  );
  assert.equal(fetcher.mock.callCount(), 0);
});

test("embeddings stay on the configured loopback endpoint and use explicit models", async (t) => {
  const { guard: spendingGuard, environment } = guard({ JARVIS_REMOTE_LLM_ENABLED: "false" });
  const provider = new OpenAIProvider({
    apiKey: "local-test",
    model: "local-chat",
    embeddingModel: "local-embed",
    baseUrl: "http://127.0.0.1:11434/v1",
    spendingGuard,
    env: environment
  });
  let requestedUrl;
  t.mock.method(globalThis, "fetch", async (url) => {
    requestedUrl = String(url);
    return new Response(JSON.stringify({ data: [{ embedding: [1, 2] }] }), {
      status: 200, headers: { "Content-Type": "application/json" }
    });
  });
  assert.deepEqual(await provider.embed("hello"), [1, 2]);
  assert.equal(requestedUrl, "http://127.0.0.1:11434/v1/embeddings");
});

test("bare shared model IDs never infer a provider", () => {
  const cfg = llmConfig({
    OPENAI_API_KEY: "test-only",
    JARVIS_LLM_MODEL: "gpt-4o-mini"
  });
  assert.equal(cfg.enabled, false);
  assert.throws(() => resolveModel("chat", cfg), /provider:model|explicit model route/i);
  assert.throws(() => llmConfig({
    OPENAI_API_KEY: "test-only",
    JARVIS_LLM_MODEL: "openai:explicit-model",
    JARVIS_LLM_CONFIG: "{not-json"
  }), /Invalid JARVIS_LLM_CONFIG/);
});

test("status output redacts credentials embedded in base URLs", () => {
  const baseUrl = "https://user:password@example.com/v1?api_key=secret&region=test#fragment";
  const cfg = llmConfig({
    OPENAI_API_KEY: "sk-test-1234",
    OPENAI_BASE_URL: baseUrl,
    JARVIS_LLM_MODEL: "openai:explicit-model"
  });
  const masked = JSON.stringify(maskedConfig(cfg));
  assert.equal(masked.includes("password"), false);
  assert.equal(masked.includes("secret"), false);
  assert.equal(masked.includes("fragment"), false);
  assert.match(masked, /region=test/);

  const router = new ProviderRouter({
    openai: { apiKey: "sk-test-1234", model: "explicit-model", baseUrl }
  });
  const status = JSON.stringify(router.getStatus());
  assert.equal(status.includes("password"), false);
  assert.equal(status.includes("secret"), false);
  assert.equal(status.includes("sk-test-1234"), false);
});

test("low-level provider and fetch entry points require explicit route IDs", async (t) => {
  const { guard: spendingGuard, environment } = guard();
  const fetcher = t.mock.method(globalThis, "fetch", async () => response());
  await assert.rejects(
    callProvider({ ...request(), model: "", spendingGuard, env: environment }),
    (error) => error.code === "MODEL_NOT_EXPLICIT"
  );
  await assert.rejects(
    guardedFetch("https://example.invalid/v1/chat", {
      method: "POST",
      body: JSON.stringify({ messages: [{ role: "user", content: "hello" }] })
    }, { spendingGuard, env: environment }),
    (error) => error.code === "PROVIDER_NOT_EXPLICIT"
  );
  assert.equal(fetcher.mock.callCount(), 0);
});

test("model fetch rejects origin relabelling and disables redirects", async (t) => {
  const { guard: spendingGuard, environment } = guard();
  const fetcher = t.mock.method(globalThis, "fetch", async () => response());
  await assert.rejects(
    guardedFetch("https://api.openai.com/v1/chat/completions", {
      method: "POST",
      body: JSON.stringify({ model: "gpt-4o-mini", messages: [] })
    }, {
      spendingGuard,
      env: environment,
      provider: "openai",
      model: "gpt-4o-mini",
      baseUrl: "http://127.0.0.1:11434/v1"
    }),
    (error) => error.code === "MODEL_URL_MISMATCH"
  );
  assert.equal(fetcher.mock.callCount(), 0);

  await guardedFetch("https://api.openai.com/v1/chat/completions", {
    method: "POST",
    body: JSON.stringify({ model: "gpt-4o-mini", messages: [] })
  }, {
    spendingGuard,
    env: environment,
    provider: "openai",
    model: "gpt-4o-mini",
    baseUrl: "https://api.openai.com/v1/chat/completions"
  });
  assert.equal(fetcher.mock.calls[0].arguments[1].redirect, "error");
});

test("streaming responses settle reported usage only after the body is consumed", async (t) => {
  const { guard: spendingGuard, environment } = guard();
  const encoder = new TextEncoder();
  const chunks = [
    'data: {"choices":[{"delta":{"content":"hi"}}]}\n\n',
    'data: {"usage":{"prompt_',
    'tokens":4,"completion_tokens":3,"total_tokens":7}}\n\n',
    'data: [DONE]\n\n'
  ];
  let requestOptions;
  t.mock.method(globalThis, "fetch", async (_url, options) => {
    requestOptions = options;
    return new Response(new ReadableStream({
      start(controller) {
        for (const chunk of chunks) controller.enqueue(encoder.encode(chunk));
        controller.close();
      }
    }), { status: 200, headers: { "Content-Type": "text/event-stream" } });
  });
  const result = await guardedFetch("https://api.openai.com/v1/chat/completions", {
    method: "POST",
    body: JSON.stringify({
      model: "gpt-4o-mini",
      messages: [{ role: "user", content: "hello" }],
      max_tokens: 32,
      stream: true
    })
  }, {
    spendingGuard,
    env: environment,
    provider: "openai",
    model: "gpt-4o-mini",
    baseUrl: "https://api.openai.com/v1/chat/completions",
    task: "quick_command"
  });
  assert.equal((await spendingGuard.ledger.snapshot()).requests[0].status, "reserved");
  assert.equal(await result.text(), chunks.join(""));
  assert.equal(requestOptions.redirect, "error");
  assert.equal(JSON.parse(requestOptions.body).max_tokens, 32);
  const row = (await spendingGuard.ledger.snapshot()).requests[0];
  assert.equal(row.status, "completed");
  assert.equal(row.usageReported, true);
  assert.equal(row.inputTokens, 4);
  assert.equal(row.outputTokens, 3);
  assert.ok(row.accountingTokens >= row.reservedTokens);
});

test("legacy adapter early DONE settles its streaming reservation", async (t) => {
  const { guard: spendingGuard, environment } = guard();
  const encoder = new TextEncoder();
  t.mock.method(globalThis, "fetch", async () => new Response(new ReadableStream({
    start(controller) {
      controller.enqueue(encoder.encode('data: {"choices":[{"delta":{"content":"hi"}}]}\n\n'));
      controller.enqueue(encoder.encode('data: {"usage":{"prompt_tokens":4,"completion_tokens":3}}\n\n'));
      controller.enqueue(encoder.encode('data: [DONE]\n\n'));
      controller.close();
    }
  }), { status: 200 }));
  const provider = new OpenAIProvider({
    apiKey: "test-only",
    model: "gpt-4o-mini",
    spendingGuard,
    env: environment
  });
  let text = "";
  for await (const chunk of provider.chatStream([{ role: "user", content: "hello" }])) text += chunk;
  assert.equal(text, "hi");
  const row = (await spendingGuard.ledger.snapshot()).requests[0];
  assert.equal(row.status, "completed");
  assert.equal(row.usageReported, true);
});

test("abandoned streams retain their reservation and cancellation does not refund it", async (t) => {
  const { guard: spendingGuard, environment } = guard({
    JARVIS_REMOTE_REQUEST_LIMIT_DAY: "1",
    JARVIS_REMOTE_REQUEST_LIMIT_MONTH: "1"
  });
  t.mock.method(globalThis, "fetch", async () => new Response(new ReadableStream({
    start(controller) { controller.enqueue(new TextEncoder().encode("data: {}\n\n")); }
  }), { status: 200 }));
  const result = await guardedFetch("https://api.openai.com/v1/chat/completions", {
    method: "POST",
    body: JSON.stringify({ model: "gpt-4o-mini", messages: [], stream: true })
  }, {
    spendingGuard,
    env: environment,
    provider: "openai",
    model: "gpt-4o-mini",
    baseUrl: "https://api.openai.com/v1/chat/completions"
  });
  const reserved = (await spendingGuard.ledger.snapshot()).requests[0];
  assert.equal(reserved.status, "reserved");
  await assert.rejects(spendingGuard.authorize(request()), (error) => error.code === "REQUEST_DAY_LIMIT");
  await result.body.cancel("test cancellation");
  const settled = (await spendingGuard.ledger.snapshot()).requests[0];
  assert.equal(settled.status, "failed");
  assert.equal(settled.accountingTokens, settled.reservedTokens);
});

test("corrupt ledger state fails closed instead of discarding records", async (t) => {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), "jarvis-spending-corrupt-"));
  t.after(() => fs.rmSync(directory, { recursive: true, force: true }));
  const ledgerPath = path.join(directory, "ledger.json");
  fs.writeFileSync(ledgerPath, JSON.stringify({
    emergencyStop: { stopped: "true" },
    requests: []
  }));
  const spendingGuard = new SpendingGuard({
    env: env(),
    ledger: new JsonSpendingLedger(ledgerPath),
    now: () => 1_800_000_000_000
  });
  await assert.rejects(spendingGuard.authorize(request()), (error) => error.code === "SPENDING_LEDGER_INVALID");
});

test("invalid spending flags and direct loopback fetches fail safely", async (t) => {
  const invalid = guard({ JARVIS_SPENDING_EMERGENCY_STOP: "not-a-boolean" });
  await assert.rejects(invalid.guard.authorize(request()), (error) => error.code === "SPENDING_CONFIG_INVALID");

  const { guard: spendingGuard, environment } = guard({ JARVIS_REMOTE_LLM_ENABLED: "false" });
  const fetcher = t.mock.method(globalThis, "fetch", async () => response());
  const result = await guardedFetch("http://127.0.0.1:11434/v1/chat/completions", {
    method: "POST",
    body: JSON.stringify({ model: "local-model", messages: [{ role: "user", content: "hello" }] })
  }, { spendingGuard, env: environment });
  assert.equal(result.status, 200);
  assert.equal((await spendingGuard.ledger.snapshot()).requests[0].local, true);
  assert.equal(fetcher.mock.callCount(), 1);
});

test("loopback records do not consume remote request budgets", async () => {
  const { guard: spendingGuard } = guard({
    JARVIS_REMOTE_REQUEST_LIMIT_DAY: "1",
    JARVIS_REMOTE_REQUEST_LIMIT_MONTH: "1"
  });
  const local = await spendingGuard.authorize(request({
    baseUrl: "http://127.0.0.1:11434/v1",
    model: "local-model"
  }));
  await local.complete({ input: 2, output: 1 });
  const remote = await spendingGuard.authorize(request());
  await remote.complete({ input: 2, output: 1 });
  await assert.rejects(spendingGuard.authorize(request()), (error) => error.code === "REQUEST_DAY_LIMIT");
  assert.equal((await spendingGuard.status()).requestsDaily, 1);
});

test("hard caps can be switched off so the provider quota is the only limit", async () => {
  const { guard: spendingGuard } = guard({
    JARVIS_REMOTE_HARD_CAPS: "false",
    JARVIS_REMOTE_REQUEST_LIMIT_DAY: "1",
    JARVIS_REMOTE_REQUEST_LIMIT_MONTH: "1",
    JARVIS_REMOTE_TOKEN_LIMIT_DAY: "1",
    JARVIS_REMOTE_TOKEN_LIMIT_MONTH: "1",
    JARVIS_REMOTE_USD_LIMIT_DAY: "0.0001",
    JARVIS_REMOTE_USD_LIMIT_MONTH: "0.0001"
  });
  const ask = { provider: "google", model: "gemini-3.5-flash-lite", messages: [{ role: "user", content: "hello" }], maxTokens: 64 };
  for (let i = 0; i < 5; i++) {
    const reservation = await spendingGuard.authorize(ask);
    await reservation.complete({ input: 300, output: 25 });
  }
  const status = await spendingGuard.status();
  assert.equal(status.capsEnabled, false);
  assert.equal(status.requestsDaily, 5);
  assert.equal(status.limits.requestsPerDay, null);
  assert.equal(status.limits.usdPerDay, null);
  assert.equal(status.remaining.usdDaily, null);
  assert.equal(status.emergencyStop, false);
});

test("hard caps stay enforced unless the owner switches them off", async () => {
  const { guard: spendingGuard } = guard({ JARVIS_REMOTE_REQUEST_LIMIT_DAY: "1" });
  const ask = { provider: "google", model: "gemini-3.5-flash-lite", messages: [{ role: "user", content: "hello" }], maxTokens: 64 };
  const first = await spendingGuard.authorize(ask);
  await first.complete({ input: 10, output: 5 });
  const status = await spendingGuard.status();
  assert.equal(status.capsEnabled, true);
  assert.equal(status.limits.requestsPerDay, 1);
  await assert.rejects(spendingGuard.authorize(ask), (error) => error.code === "REQUEST_DAY_LIMIT");
});
