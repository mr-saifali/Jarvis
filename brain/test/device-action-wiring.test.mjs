import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { LocalJsonStore } from "../src/store.mjs";
import { planDeterministic, planCommand } from "../src/planner.mjs";
import { dispatchCommand } from "../src/engine.mjs";
import { routeAndExecute } from "../src/chat/action-router.mjs";
import { taskTier, getSpendingGuard, clearSpendingGuardCacheForTests } from "../src/llm/spending-guard.mjs";
import { failureHint } from "../src/llm/failure-hints.mjs";
import { createApiHandler } from "../api/index.mjs";
import { enableRemoteRequestsForTests } from "./remote-test-helper.mjs";

function fixture(t) {
  const dir = mkdtempSync(path.join(tmpdir(), "jarvis-wiring-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return new LocalJsonStore(path.join(dir, "state.json"));
}

const ENV_KEYS = [
  "JARVIS_LLM_MODEL", "JARVIS_LLM_SMART_MODEL", "JARVIS_LLM_FAST_MODEL",
  "JARVIS_LLM_FRONTIER_MODEL", "JARVIS_AGENT_MODE", "OPENAI_API_KEY",
  "GEMINI_API_KEY", "GOOGLE_API_KEY", "GEMINI_FLASH_MODEL"
];

function withEnv(overrides, fn) {
  const saved = new Map(ENV_KEYS.map((k) => [k, process.env[k]]));
  for (const k of ENV_KEYS) delete process.env[k];
  for (const [k, v] of Object.entries(overrides)) if (v !== undefined) process.env[k] = v;
  clearSpendingGuardCacheForTests();
  return Promise.resolve().then(fn).finally(() => {
    for (const [k, v] of saved) {
      if (v === undefined) delete process.env[k];
      else process.env[k] = v;
    }
    clearSpendingGuardCacheForTests();
  });
}

test("compound workflow planning rides the smart tier, not the frontier gate", async () => {
  const restore = enableRemoteRequestsForTests({ JARVIS_REMOTE_FRONTIER_ENABLED: "false" });
  try {
    assert.equal(taskTier("multi_step_automation"), "smart");
    assert.equal(taskTier("workflow_planning"), "smart");
    assert.equal(taskTier("complex_planning"), "frontier");
    const guard = getSpendingGuard();
    await guard.authorize({ task: "multi_step_automation", messages: [{ role: "user", content: "hi" }], maxTokens: 100 });
    await assert.rejects(
      guard.authorize({ task: "complex_planning", messages: [{ role: "user", content: "hi" }], maxTokens: 100 }),
      (err) => err.code === "FRONTIER_DISABLED"
    );
  } finally {
    restore();
  }
});

test("common Hinglish device commands plan deterministically without a model", async () => {
  await withEnv({}, async () => {
    const cases = [
      ["Spotify kholo", ["open_app"]],
      ["phone ki settings kholo", ["open_app"]],
      ["wifi settings kholo", ["open_settings"]],
      ["Mom ko WhatsApp bhejo ki main aa raha hoon", ["open_app", "send_message"]],
      ["WhatsApp pe Mom ko aa gaya bhejo", ["open_app", "send_message"]],
      ["Mom ko SMS bhejo dawa aa gayi", ["send_sms"]],
      ["Mom ko call karo", ["make_call"]],
      ["call Dad karo", ["make_call"]],
      ["Rahul ko phone lagao", ["make_call"]],
      ["torch on karo", ["set_flashlight"]],
      ["DND chalu karo", ["set_dnd"]]
    ];
    for (const [prompt, expected] of cases) {
      const plan = planDeterministic(prompt, new Date());
      assert.deepEqual(plan.actions.map((a) => a.type), expected, prompt);
      assert.equal(plan.actions.every((a) => !a.label.startsWith("Execute intent:")), true, prompt);
    }
    // Questions must not be turned into sensitive send/call actions.
    const question = planDeterministic("Mom ko WhatsApp kaise bhejein?", new Date());
    assert.equal(question.actions.some((a) => a.type === "send_message"), false);
  });
});

test("action planner follows the configured provider route, not a Gemini-only shortcut", async t => {
  const restore = enableRemoteRequestsForTests();
  await withEnv({ OPENAI_API_KEY: "sk-test", JARVIS_LLM_MODEL: "openai:test-action-model" }, async () => {
    const fetcher = t.mock.method(globalThis, "fetch", async (url, options) => {
      assert.match(String(url), /openai\.com/);
      assert.equal(JSON.parse(options.body).model, "test-action-model");
      return new Response(JSON.stringify({
        choices: [{ message: { content: JSON.stringify({ steps: [{ tool: "open_app", value: "Spotify" }] }) } }],
        usage: { prompt_tokens: 20, completion_tokens: 10 }
      }), { status: 200, headers: { "Content-Type": "application/json" } });
    });
    const result = await planCommand("Gaane waala hara app chala do");
    assert.equal(result.actions[0].type, "open_app");
    assert.equal(result.actions[0].app, "Spotify");
    assert.equal(fetcher.mock.callCount(), 1);
  }).finally(restore);
});

test("agent runs by default on compound work with a single smart model route", async t => {
  const restore = enableRemoteRequestsForTests({ JARVIS_REMOTE_FRONTIER_ENABLED: "false" });
  await withEnv({ OPENAI_API_KEY: "sk-test", JARVIS_LLM_MODEL: "openai:test-agent-model" }, async () => {
    const store = fixture(t);
    const fetcher = t.mock.method(globalThis, "fetch", async () =>
      new Response(JSON.stringify({
        choices: [{ message: { content: JSON.stringify({
          summary: "Set DND and open Spotify",
          actions: [
            { tool: "set_dnd", arguments: { enabled: true } },
            { tool: "open_app", arguments: { app: "Spotify" } }
          ]
        }) } }],
        usage: { prompt_tokens: 30, completion_tokens: 20 }
      }), { status: 200, headers: { "Content-Type": "application/json" } })
    );
    const result = await dispatchCommand(store, {
      deviceId: "sim-pixel-9",
      prompt: "DND chalu karo, phir Spotify kholo aur gaana bajao"
    });
    assert.equal(result.kind, "agent");
    assert.equal(result.agentStatus, "model");
    assert.deepEqual(result.command.actions.map((a) => a.type), ["set_dnd", "open_app"]);
    assert.ok(fetcher.mock.callCount() >= 1);
  }).finally(restore);
});

test("blocked actions surface an honest reason and exact fix", async t => {
  const restore = enableRemoteRequestsForTests({ JARVIS_REMOTE_LLM_ENABLED: "false" });
  await withEnv({ OPENAI_API_KEY: "sk-test", JARVIS_LLM_MODEL: "openai:test-model" }, async () => {
    const hint = failureHint({ code: "FRONTIER_DISABLED" });
    assert.match(hint.reason, /switched off/i);
    assert.match(hint.fix, /JARVIS_REMOTE_FRONTIER_ENABLED=true/);
    const store = fixture(t);
    await store.upsertDevice({ id: "test-phone", name: "Test Phone", model: "Pixel", type: "android", online: true });
    const result = await routeAndExecute(store, {
      message: "torch on karo, phir gaane waala hara app chala do",
      deviceId: "test-phone",
      source: "device"
    });
    assert.match(result.reply, /Remote model requests are switched off/);
    assert.match(result.reply, /JARVIS_REMOTE_LLM_ENABLED=true/);
    assert.equal(result.actionResult.code, "REMOTE_LLM_DISABLED");
  }).finally(restore);
});

function invoke(handler, { method = "POST", url, body = null, headers = {} }) {
  return new Promise((resolve, reject) => {
    const payload = body === null ? "" : JSON.stringify(body);
    const req = {
      method,
      url,
      headers: { "content-type": "application/json", ...headers },
      async *[Symbol.asyncIterator]() { if (payload) yield Buffer.from(payload); }
    };
    const chunks = [];
    const res = {
      statusCode: 200,
      setHeader() {},
      write(chunk) { if (chunk) chunks.push(Buffer.from(chunk)); },
      end(chunk) {
        if (chunk) chunks.push(Buffer.from(chunk));
        try { resolve({ status: this.statusCode, data: JSON.parse(Buffer.concat(chunks).toString() || "{}") }); }
        catch (error) { reject(error); }
      }
    };
    Promise.resolve(handler(req, res)).catch(reject);
  });
}

test("chat session returns the real denial code, reason and fix without queuing work", async t => {
  const restore = enableRemoteRequestsForTests({ JARVIS_REMOTE_LLM_ENABLED: "false" });
  const oldToken = process.env.JARVIS_OPERATOR_TOKEN;
  process.env.JARVIS_OPERATOR_TOKEN = "wiring-operator";
  try {
    const store = fixture(t);
    await store.upsertDevice({ id: "test-phone", name: "Test Phone", model: "Pixel", type: "android", online: true });
    const handler = createApiHandler(() => store);
    await withEnv({
      OPENAI_API_KEY: "sk-test",
      JARVIS_LLM_MODEL: "openai:test-model",
      JARVIS_DEVICE_TOKENS: JSON.stringify({ "test-phone": "wiring-device" })
    }, async () => {
      const result = await invoke(handler, {
        method: "POST",
        url: "/api/chat/session",
        headers: { "x-jarvis-token": "wiring-device" },
        body: { deviceId: "test-phone", message: "torch on karo, phir gaane waala hara app chala do" }
      });
      assert.equal(result.status, 200);
      assert.equal(result.data.code, "REMOTE_LLM_DISABLED");
      assert.match(result.data.reason, /switched off/i);
      assert.match(result.data.fix, /JARVIS_REMOTE_LLM_ENABLED=true/);
      assert.match(result.data.reply, /JARVIS_REMOTE_LLM_ENABLED=true/);
      assert.equal((await store.listCommands()).length, 0);
    });
  } finally {
    if (oldToken === undefined) delete process.env.JARVIS_OPERATOR_TOKEN;
    else process.env.JARVIS_OPERATOR_TOKEN = oldToken;
    restore();
  }
});
