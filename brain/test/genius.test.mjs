import test from "node:test";
import assert from "node:assert/strict";
import { AGENT_PRESETS, agentPresetConfig, configuredProviders, modelTurn } from "../src/harness/providers.mjs";
import { runHarness, harnessStatus, harnessConfig } from "../src/harness/index.mjs";
import { verifyReply, criticPass, toolEvidence } from "../src/harness/verify.mjs";
import { PHONE_TOOLS, PHONE_TOOL_NAMES } from "../src/harness/tools.mjs";
import { createAgentRun, advanceAgentRun, pauseAgentRun } from "../src/harness/runs.mjs";
import { LocalJsonStore } from "../src/store.mjs";
import { PRICES } from "../src/llm/models.mjs";

function env(overrides = {}) {
  return {
    JARVIS_REMOTE_LLM_ENABLED: "true",
    JARVIS_REMOTE_REQUEST_LIMIT_DAY: "100", JARVIS_REMOTE_REQUEST_LIMIT_MONTH: "1000",
    JARVIS_REMOTE_TOKEN_LIMIT_DAY: "250000", JARVIS_REMOTE_TOKEN_LIMIT_MONTH: "2000000",
    JARVIS_REMOTE_USD_LIMIT_REQUEST: "1", JARVIS_REMOTE_USD_LIMIT_DAY: "5", JARVIS_REMOTE_USD_LIMIT_MONTH: "50",
    JARVIS_SPENDING_LEDGER_PATH: `/tmp/genius-ledger-${Date.now()}-${Math.random().toString(36).slice(2)}.json`,
    ...overrides
  };
}

function tempStore() {
  return new LocalJsonStore(`/tmp/genius-store-${Date.now()}-${Math.random().toString(36).slice(2)}.json`);
}

test("frontier presets choose explicit model IDs + effort, never bypass keys or spending", () => {
  assert.equal(AGENT_PRESETS.astra.model, "gpt-6.3-astra");
  assert.equal(AGENT_PRESETS.codex.effort, "xhigh");
  assert.equal(AGENT_PRESETS.opus.model, "claude-opus-5-6");

  const astra = configuredProviders(env({ JARVIS_AGENT_PRESET: "astra", OPENAI_API_KEY: "k" }));
  assert.equal(astra.length, 1);
  assert.equal(astra[0].model, "gpt-6.3-astra");
  assert.equal(astra[0].effort, "high");

  const explicit = configuredProviders(env({ JARVIS_AGENT_PRESET: "astra", OPENAI_API_KEY: "k", OPENAI_MODEL: "gpt-6.2-astra" }));
  assert.equal(explicit[0].model, "gpt-6.2-astra");

  // No key -> no provider, even with a preset.
  assert.deepEqual(configuredProviders({ JARVIS_AGENT_PRESET: "astra" }), []);
  assert.equal(agentPresetConfig({ JARVIS_AGENT_PERSISTENT_MODE: "true" }).persistentMode, true);
  assert.equal(agentPresetConfig({ JARVIS_AGENT_REASONING_EFFORT: "bogus" }).effort, "");
  assert.ok(harnessStatus(env({ JARVIS_AGENT_PRESET: "opus", ANTHROPIC_API_KEY: "k" }))[0].preset === "opus");
  assert.equal(harnessConfig(env({ JARVIS_AGENT_CRITIC: "true", JARVIS_AGENT_PERSISTENT_MODE: "true" })).critic, true);
});

test("frontier model prices are in the spending table so USD caps bite", () => {
  assert.deepEqual(PRICES["gpt-6.3-astra"], { input: 8, output: 40, cacheRead: 0.4 });
  assert.deepEqual(PRICES["gpt-6.2-astra"], { input: 8, output: 40, cacheRead: 0.4 });
  assert.deepEqual(PRICES["claude-opus-5-6"], { input: 4, output: 20, cacheRead: 0.4 });
});

test("reasoning effort is sent to OpenAI and model-unavailable triggers honest fallback", async () => {
  const realFetch = globalThis.fetch;
  const bodies = [];
  globalThis.fetch = async (url, opts) => {
    bodies.push(JSON.parse(opts.body));
    if (String(url).includes("anthropic")) {
      return Response.json({ error: { message: "model gpt-9-does-not-exist not found" } }, { status: 404 });
    }
    return Response.json({ choices: [{ message: { content: "Theek hai." } }], usage: { prompt_tokens: 10, completion_tokens: 5 } });
  };
  try {
    const e = env({ JARVIS_AGENT_PRESET: "codex", JARVIS_AGENT_PROVIDERS: "anthropic,openai", OPENAI_API_KEY: "k", ANTHROPIC_API_KEY: "k", ANTHROPIC_MODEL: "gpt-9-does-not-exist" });
    const r = await modelTurn({ system: "sys", transcript: [{ role: "user", text: "hi" }], tools: [], maxTokens: 200, env: e });
    assert.equal(r.provider, "openai");
    assert.equal(r.model, "gpt-6.3-astra");
    assert.equal(r.attempts.length, 1);
    assert.equal(r.attempts[0].code || "MODEL_UNAVAILABLE", "MODEL_UNAVAILABLE");
    assert.equal(bodies[1].reasoning_effort, "xhigh");
    assert.equal(bodies[1].model, "gpt-6.3-astra");
  } finally { globalThis.fetch = realFetch; }
});

test("deterministic verifier catches unsupported action claims and redacts secrets", () => {
  const unverified = verifyReply({
    reply: "Maine WhatsApp bhej diya. OTP: 123456",
    transcript: [{ role: "assistant", calls: [{ id: "a", name: "web_search", args: {} }] }, { role: "tool", results: [{ id: "a", name: "web_search", output: "result" }] }]
  });
  assert.equal(unverified.ok, false);
  assert.ok(unverified.issues.includes("unverified_sent"));
  assert.ok(unverified.issues.includes("secret_in_reply"));
  assert.match(unverified.reply, /\[redacted\]/);
  assert.match(unverified.reply, /verify nahi ho paayi/);

  const verified = verifyReply({
    reply: "WhatsApp bhej diya.",
    transcript: [{ role: "assistant", calls: [{ id: "a", name: "send_whatsapp", args: {} }] }, { role: "tool", results: [{ id: "a", name: "send_whatsapp", output: "Sent request to Android; delivery not confirmed." }] }]
  });
  assert.equal(verified.ok, true);
  assert.equal(toolEvidence([{ role: "assistant", calls: [{ id: "x", name: "send_sms" }] }, { role: "tool", results: [{ id: "x", output: "User did not allow." }] }])[0].ok, false);
});

test("optional critic pass is off by default and audited when enabled", async () => {
  const realFetch = globalThis.fetch;
  globalThis.fetch = async () => Response.json({
    choices: [{ message: { content: '{"reply":"SMS nahi bheja gaya — approval nahi mili.","unverified":["send_sms"]}' } }],
    usage: { prompt_tokens: 20, completion_tokens: 10 }
  });
  try {
    assert.deepEqual(await criticPass({ draft: "SMS bhej diya", transcript: [], env: env() }), { enabled: false, used: false });
    const out = await criticPass({ draft: "SMS bhej diya", transcript: [], env: env({ JARVIS_AGENT_CRITIC: "true", JARVIS_AGENT_PRESET: "codex", OPENAI_API_KEY: "k" }) });
    assert.equal(out.used, true);
    assert.match(out.reply, /nahi bheja/);
    assert.deepEqual(out.unverified, ["send_sms"]);
  } finally { globalThis.fetch = realFetch; }
});

test("browser computer-use tools are exposed to the model", () => {
  const names = PHONE_TOOLS.map((t) => t.name);
  for (const n of ["browser_navigate", "browser_read_dom", "browser_click", "browser_fill", "browser_scroll", "browser_page_text"]) {
    assert.ok(PHONE_TOOL_NAMES.has(n), `${n} missing`);
  }
  assert.ok(names.length >= 31);
  assert.equal(PHONE_TOOLS.find((t) => t.name === "browser_click").parameters.required.includes("index"), true);
});

test("harness self-repair adds a hint and disables a tool after 3 failures", async () => {
  const realFetch = globalThis.fetch;
  globalThis.fetch = async () => Response.json({
    choices: [{ message: { content: "Screen abhi padha nahi ja raha, maaf karo." } }],
    usage: { prompt_tokens: 10, completion_tokens: 5 }
  });
  try {
    const e = env({ JARVIS_AGENT_PRESET: "codex", JARVIS_AGENT_PROVIDERS: "openai", OPENAI_API_KEY: "k" });
    const store = tempStore();
    let r = await runHarness({
      store, env: e,
      transcript: [{ role: "assistant", calls: [{ id: "f1", name: "tap", args: { index: 1 } }] }],
      state: { pendingIds: ["f1"], pendingServer: [], failures: {}, repairs: 0, disabledTools: [] },
      toolResults: [{ id: "f1", name: "tap", output: "Error: tap failed" }]
    });
    assert.match(r.transcript.find((t) => t.role === "tool").results[0].output, /Attempt 1\/3/);
    assert.equal(r.state.repairs, 1);

    // Simulate a third consecutive failure -> tool disabled.
    r = await runHarness({
      store, env: e,
      transcript: [{ role: "assistant", calls: [{ id: "f2", name: "tap", args: { index: 1 } }] }],
      state: { pendingIds: ["f2"], pendingServer: [], failures: { tap: 2 }, repairs: 2, disabledTools: [] },
      toolResults: [{ id: "f2", name: "tap", output: "Error: tap failed" }]
    });
    assert.match(r.transcript.find((t) => t.role === "tool").results[0].output, /Stop retrying/);
    assert.ok(r.state.disabledTools.includes("tap"));
  } finally { globalThis.fetch = realFetch; }
});

test("persistent run checkpoints across phone tools, resume and pause", async () => {
  const realFetch = globalThis.fetch;
  let n = 0;
  globalThis.fetch = async (url, opts) => {
    if (String(url).includes("anthropic")) return Response.json({ error: { message: "overloaded" } }, { status: 529 });
    n++;
    const body = JSON.parse(opts.body);
    const last = body.messages[body.messages.length - 1];
    if (last.role === "tool") {
      return Response.json({ choices: [{ message: { content: "Torch on kar di." } }], usage: { prompt_tokens: 10, completion_tokens: 5 } });
    }
    return Response.json({ choices: [{ message: { content: "", tool_calls: [{ id: "c1", type: "function", function: { name: "phone_action", arguments: '{"action":"flashlight_on"}' } }] } }], usage: { prompt_tokens: 10, completion_tokens: 5 } });
  };
  try {
    const store = tempStore();
    const e = env({ JARVIS_AGENT_PRESET: "codex", JARVIS_AGENT_PROVIDERS: "openai", OPENAI_API_KEY: "k", JARVIS_AGENT_PERSISTENT_MODE: "true" });
    const created = await createAgentRun(store, { title: "Room bright karo", goal: "room me torch jalao", deviceId: "phone-1", env: e });
    assert.equal(created.status, "active");
    assert.equal(created.state.steps, 0);

    const first = await advanceAgentRun(store, { id: created.id, env: e });
    assert.equal(first.run.status, "waiting_phone");
    assert.equal(first.result.calls[0].name, "phone_action");

    const pending = await advanceAgentRun(store, { id: created.id, env: e });
    assert.equal(pending.result.reason, "PENDING_PHONE_TOOLS");

    const second = await advanceAgentRun(store, { id: created.id, toolResults: [{ id: "c1", name: "phone_action", output: "ok" }], env: e });
    assert.equal(second.run.status, "done");
    assert.match(second.run.last_reply, /Torch/);
    assert.equal(second.run.steps, 2);
    assert.equal(second.run.progress.length, 3);

    const other = await createAgentRun(store, { title: "Doosra kaam", goal: "kuch aur", deviceId: "phone-1", env: e });
    const paused = await pauseAgentRun(store, other.id);
    assert.equal(paused.status, "paused");
    const afterPause = await advanceAgentRun(store, { id: other.id, env: e });
    assert.equal(afterPause.result.reason, "USER_PAUSED");
  } finally { globalThis.fetch = realFetch; }
});
