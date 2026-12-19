import test from "node:test";
import assert from "node:assert/strict";
import { llmConfig, resolveModel, computeCostUsd, ModelUnavailable, maskedConfig } from "../src/llm/models.mjs";
import { parseJSON, llmJSON, llmComplete } from "../src/llm/index.mjs";
import { classifyTask, suggestModelUse } from "../src/llm/router.mjs";
import { enableRemoteRequestsForTests } from "./remote-test-helper.mjs";

const restoreRemoteRequests = enableRemoteRequestsForTests();
test.after(restoreRemoteRequests);

test("LLM config is env-driven and masks keys", () => {
  const original = { ...process.env };
  try {
    process.env.ANTHROPIC_API_KEY = "sk-ant-test-1234567890";
    process.env.OPENAI_API_KEY = "sk-openai-test-1234567890";
    process.env.JARVIS_LLM_SMART_MODEL = "openai:gpt-6-astra";
    const cfg = llmConfig();
    assert.equal(cfg.enabled, true);
    assert.equal(cfg.models.smart.provider, "openai");
    assert.equal(cfg.models.smart.model, "gpt-6-astra");
    const masked = maskedConfig(cfg);
    assert.match(masked.providers.anthropic.apiKey, /^sk-a••••/);
    assert.equal(masked.providers.anthropic.apiKey.includes("test-1234"), false);
    const resolved = resolveModel("plan", cfg);
    assert.equal(resolved.provider, "openai");
    assert.equal(resolved.model, "gpt-6-astra");
    assert.equal(resolved.tier, "smart");
  } finally {
    for (const k of Object.keys(process.env)) if (!(k in original)) delete process.env[k];
    Object.assign(process.env, original);
  }
});

test("No provider key means no model route", () => {
  const original = process.env.ANTHROPIC_API_KEY;
  delete process.env.ANTHROPIC_API_KEY;
  try {
    const cfg = llmConfig();
    assert.equal(cfg.enabled, false);
    assert.throws(() => resolveModel("plan", cfg), ModelUnavailable);
  } finally {
    if (original) process.env.ANTHROPIC_API_KEY = original;
  }
});

test("Cost math follows the pricing table", () => {
  const cost = computeCostUsd("claude-opus-5-5", { input: 1_000_000, output: 1_000_000 });
  assert.equal(cost, 24);
  assert.equal(computeCostUsd("unknown-model", { input: 1_000_000, output: 1_000_000 }), 0);
});

test("parseJSON handles fenced and prose-wrapped payloads", () => {
  assert.deepEqual(parseJSON('```json\n{"a":1}\n```'), { a: 1 });
  assert.deepEqual(parseJSON('Here you go: {"a":2} done'), { a: 2 });
  assert.equal(parseJSON("not json"), null);
});

test("Router classifies memory, chat and plan tasks", () => {
  assert.equal(classifyTask("yaad rakho: meri meeting kal 3 baje"), "memory_write");
  assert.equal(classifyTask("yaad hai kya mera birthday?"), "memory_read");
  assert.equal(classifyTask("hello Marcus"), "chat");
  assert.equal(classifyTask("DND chalu karo"), "plan");
  assert.equal(
    suggestModelUse("do something weird xyz", { actions: [{ label: "Execute intent: do something weird xyz" }] }).use,
    true
  );
  assert.equal(suggestModelUse("turn on flashlight", { actions: [{ label: "Turn on flashlight" }] }).use, false);
});

test("OpenAI-compatible adapter normalises content, tools and usage", async () => {
  const originalFetch = global.fetch;
  try {
    global.fetch = async (url, opts) => {
      assert.match(url, /\/chat\/completions$/);
      const body = JSON.parse(opts.body);
      assert.equal(body.model, "gpt-6-astra");
      return new Response(
        JSON.stringify({
          choices: [
            {
              message: {
                content: "hello",
                tool_calls: [{ function: { name: "set_dnd", arguments: '{"enabled":true}' } }]
              }
            }
          ],
          usage: { prompt_tokens: 10, completion_tokens: 4, prompt_tokens_details: { cached_tokens: 2 } }
        }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    };
    process.env.OPENAI_API_KEY = "sk-test";
    process.env.JARVIS_LLM_SMART_MODEL = "openai:gpt-6-astra";
    const out = await llmComplete({ task: "plan", messages: [{ role: "user", content: "x" }] });
    assert.equal(out.content, "hello");
    assert.deepEqual(out.toolCalls, [{ name: "set_dnd", arguments: { enabled: true } }]);
    assert.equal(out.usage.input, 10);
    assert.equal(out.usage.cacheRead, 2);
    assert.equal(out.trace.cost_usd > 0, true);
  } finally {
    global.fetch = originalFetch;
    delete process.env.OPENAI_API_KEY;
    delete process.env.JARVIS_LLM_SMART_MODEL;
  }
});

test("Anthropic adapter maps system prompt, tools and usage", async () => {
  const originalFetch = global.fetch;
  try {
    global.fetch = async (url, opts) => {
      assert.match(url, /\/v1\/messages$/);
      const body = JSON.parse(opts.body);
      assert.equal(body.system, "be safe");
      assert.equal(body.tools[0].name, "remember");
      return new Response(
        JSON.stringify({
          content: [
            { type: "text", text: "ok" },
            { type: "tool_use", name: "remember", input: { text: "favorite tea" } }
          ],
          usage: { input_tokens: 5, output_tokens: 3, cache_read_input_tokens: 1 }
        }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    };
    process.env.ANTHROPIC_API_KEY = "sk-ant-test";
    process.env.JARVIS_LLM_SMART_MODEL = "anthropic:claude-test";
    const out = await llmComplete({
      task: "memory_write",
      messages: [
        { role: "system", content: "be safe" },
        { role: "user", content: "remember" }
      ],
      tools: [{ name: "remember", description: "save", parameters: { type: "object" } }]
    });
    assert.equal(out.content, "ok");
    assert.deepEqual(out.toolCalls, [{ name: "remember", arguments: { text: "favorite tea" } }]);
    assert.equal(out.usage.cacheRead, 1);
  } finally {
    global.fetch = originalFetch;
    delete process.env.ANTHROPIC_API_KEY;
  }
});

test("llmJSON falls back to parsing fenced text", async () => {
  const originalFetch = global.fetch;
  try {
    global.fetch = async () =>
      new Response(JSON.stringify({ choices: [{ message: { content: '```json\n{"ok":true}\n```' } }] }), {
        status: 200,
        headers: { "Content-Type": "application/json" }
      });
    process.env.OPENAI_API_KEY = "sk-test";
    process.env.JARVIS_LLM_SMART_MODEL = "openai:gpt-6-astra";
    const out = await llmJSON({
      task: "plan",
      messages: [{ role: "user", content: "plan" }],
      schema: { type: "object", properties: { ok: { type: "boolean" } } }
    });
    assert.deepEqual(out.data, { ok: true });
  } finally {
    global.fetch = originalFetch;
    delete process.env.OPENAI_API_KEY;
    delete process.env.JARVIS_LLM_SMART_MODEL;
  }
});
