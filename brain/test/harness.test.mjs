import test from "node:test";
import assert from "node:assert/strict";
import { runHarness } from "../src/harness/index.mjs";
import { configuredProviders } from "../src/harness/providers.mjs";

const baseEnv = {
  JARVIS_REMOTE_LLM_ENABLED: "true",
  JARVIS_REMOTE_REQUEST_LIMIT_DAY: "100", JARVIS_REMOTE_REQUEST_LIMIT_MONTH: "1000",
  JARVIS_REMOTE_TOKEN_LIMIT_DAY: "250000", JARVIS_REMOTE_TOKEN_LIMIT_MONTH: "2000000",
  JARVIS_REMOTE_USD_LIMIT_REQUEST: "1", JARVIS_REMOTE_USD_LIMIT_DAY: "5", JARVIS_REMOTE_USD_LIMIT_MONTH: "50",
  ANTHROPIC_API_KEY: "test", ANTHROPIC_MODEL: "claude-sonnet-5-5",
  OPENAI_API_KEY: "test", OPENAI_MODEL: "gpt-5.6"
};

test("provider order respects JARVIS_AGENT_PROVIDERS and needs key+model", () => {
  assert.deepEqual(configuredProviders({ ...baseEnv, JARVIS_AGENT_PROVIDERS: "openai,anthropic" }).map((p) => p.name), ["openai", "anthropic"]);
  assert.deepEqual(configuredProviders({ OPENAI_API_KEY: "x" }), []);
});

test("not configured is reported, not faked", async () => {
  await assert.rejects(runHarness({ goal: "hi", store: {}, env: {} }), /HARNESS_NOT_CONFIGURED/);
});

test("phone tool round-trip and fallback from Anthropic 529 to OpenAI", async () => {
  const realFetch = globalThis.fetch;
  let n = 0;
  globalThis.fetch = async (url, opts) => {
    const u = String(url);
    if (u.includes("anthropic")) return new Response(JSON.stringify({ error: { message: "overloaded" } }), { status: 529 });
    if (u.includes("openai")) {
      n++;
      const body = JSON.parse(opts.body);
      const last = body.messages[body.messages.length - 1];
      if (last.role === "tool") {
        return Response.json({ choices: [{ message: { content: "Torch on kar di." } }], usage: { prompt_tokens: 10, completion_tokens: 5 } });
      }
      return Response.json({ choices: [{ message: { content: "", tool_calls: [{ id: "c1", type: "function", function: { name: "phone_action", arguments: "{\"action\":\"flashlight_on\"}" } }] } }], usage: { prompt_tokens: 10, completion_tokens: 5 } });
    }
    return realFetch(url, opts);
  };
  try {
    const env = { ...baseEnv, JARVIS_SPENDING_LEDGER_PATH: `/tmp/harness-ledger-${Date.now()}.json` };
    const store = {};
    const r1 = await runHarness({ goal: "torch jalao", store, env });
    assert.equal(r1.status, "phone");
    assert.equal(r1.calls[0].name, "phone_action");
    const r2 = await runHarness({ transcript: r1.transcript, state: r1.state, toolResults: [{ id: "c1", output: "ok" }], store, env });
    assert.equal(r2.status, "done");
    assert.match(r2.reply, /Torch/);
    assert.equal(n, 2);
  } finally { globalThis.fetch = realFetch; }
});

test("Saif's persona intro and data-pack catalog reach the model; charter loads on demand", async () => {
  const realFetch = globalThis.fetch;
  const systems = [];
  globalThis.fetch = async (url, opts) => {
    const body = JSON.parse(opts.body);
    systems.push(body.system ? JSON.stringify(body.system) : JSON.stringify(body.messages?.[0]?.content || ""));
    return new Response(JSON.stringify({ content: [{ type: "text", text: "Haan Saif." }], stop_reason: "end_turn", usage: { input_tokens: 10, output_tokens: 3 } }), { status: 200 });
  };
  try {
    await runHarness({ goal: "main kaun hoon?", store: {}, env: { ...baseEnv, JARVIS_AGENT_PROVIDERS: "anthropic" } });
  } finally { globalThis.fetch = realFetch; }
  assert.match(systems[0], /personal OS/);
  assert.match(systems[0], /Available data packs/);
  assert.match(systems[0], /persona:identity,loyalty,safety/);
});
