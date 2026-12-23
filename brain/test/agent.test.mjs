import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { LocalJsonStore } from "../src/store.mjs";
import { validateToolCall, validateActions, TOOL_NAMES, isSensitiveTool } from "../src/agent/tools.mjs";
import { validatePlan, planHybrid } from "../src/agent/planner.mjs";
import { dispatchAgentCommand, dispatchCommand } from "../src/engine.mjs";
import { enableRemoteRequestsForTests } from "./remote-test-helper.mjs";

const restoreRemoteRequests = enableRemoteRequestsForTests();
test.after(restoreRemoteRequests);

function fixture(t) {
  const dir = mkdtempSync(path.join(tmpdir(), "jarvis-agent-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return new LocalJsonStore(path.join(dir, "state.json"));
}

test("Tool validation bounds values and rejects unknown tools", () => {
  const action = validateToolCall("set_brightness", { level: 999 });
  assert.equal(action.type, "set_brightness");
  assert.equal(action.level, 100);
  assert.throws(() => validateToolCall("nope_tool", {}), /Unknown tool/);
  assert.throws(() => validateToolCall("set_alarm", { time: "25:00" }), /HH:MM/);
  assert.throws(() => validateToolCall("send_message", { recipient: "Mom" }), /message/);
  assert.equal(isSensitiveTool("send_message"), true);
  assert.equal(isSensitiveTool("set_dnd"), false);
  assert.ok(TOOL_NAMES.length >= 25);
});

test("take_photo is an approval-gated tool with a camera facing argument", () => {
  assert.ok(TOOL_NAMES.includes("take_photo"));
  assert.equal(isSensitiveTool("take_photo"), true);
  const front = validateToolCall("take_photo", {});
  assert.equal(front.type, "take_photo");
  assert.equal(front.camera, "front");
  assert.equal(front.requiresConfirm, true);
  assert.equal(front.requiresUnlock, true);
  const back = validateToolCall("take_photo", { camera: "back" });
  assert.equal(back.camera, "back");
  const actions = validateActions([{ tool: "take_photo", arguments: { camera: "front" } }]);
  assert.equal(actions[0].type, "take_photo");
});

test("Sandbox terminal is a sensitive, approval-gated tool with validated input", () => {
  assert.ok(TOOL_NAMES.includes("run_sandbox_command"));
  assert.equal(isSensitiveTool("run_sandbox_command"), true);
  const action = validateToolCall("run_sandbox_command", { command: "pwd && ls -la" });
  assert.equal(action.type, "run_sandbox_command");
  assert.equal(action.command, "pwd && ls -la");
  assert.equal(action.timeoutMs, 20000);
  assert.equal(action.requiresConfirm, true);
  assert.equal(action.risk, "sensitive");
  const clamped = validateToolCall("run_sandbox_command", { command: "sleep 60", timeoutMs: 999999 });
  assert.equal(clamped.timeoutMs, 30000);
  assert.throws(() => validateToolCall("run_sandbox_command", { command: "  " }), /needs a command/);
  assert.throws(() => validateToolCall("run_sandbox_command", { command: "x".repeat(20001) }), /too long/);
});

test("validateActions strips unknown entries and keeps valid ones", () => {
  const actions = validateActions([
    { tool: "set_dnd", arguments: { enabled: true } },
    { tool: "bogus", arguments: {} },
    { type: "set_flashlight", enabled: false }
  ]);
  assert.deepEqual(actions.map((a) => a.type), ["set_dnd", "set_flashlight"]);
  assert.throws(() => validateActions([{ tool: "bogus" }]), /No usable actions/);
});

test("validatePlan attaches memory and approval flags", () => {
  const plan = validatePlan(
    {
      goal: "focus",
      summary: "Focus mode",
      actions: [{ tool: "set_dnd", arguments: { enabled: true } }],
      remember: ["meeting at 3"]
    },
    "DND on"
  );
  assert.equal(plan.actions.length, 1);
  assert.deepEqual(plan.remember, ["meeting at 3"]);
  assert.equal(plan.needsApproval, false);
  const sensitive = validatePlan({
    actions: [{ tool: "send_message", arguments: { recipient: "Mom", message: "hi" } }]
  });
  assert.equal(sensitive.needsApproval, true);
});

test("planHybrid keeps the deterministic plan and falls back without a model", async t => {
  const store = fixture(t);
  const deterministic = { kind: "command", summary: "ok", actions: [{ type: "set_dnd", label: "DND on", enabled: true }] };
  const out = await planHybrid(store, { prompt: "DND on", deterministic });
  assert.equal(out.source, "deterministic");
  assert.equal(out.plan.actions[0].type, "set_dnd");
});

test("Agent executes a validated model plan and logs the command", async t => {
  const store = fixture(t);
  const originalFetch = global.fetch;
  const originalKey = process.env.OPENAI_API_KEY;
  try {
    process.env.OPENAI_API_KEY = "sk-test";
    process.env.JARVIS_LLM_SMART_MODEL = "openai:gpt-6-astra";
    global.fetch = async (url, opts) => {
      const body = JSON.parse(opts.body);
      const system = JSON.stringify(body.messages || []);
      if (system.includes("durable personal facts")) {
        return new Response(
          JSON.stringify({
            choices: [{ message: { content: JSON.stringify({ facts: [{ kind: "preference", text: "likes focus mode", salience: 0.8 }] }) } }],
            usage: { prompt_tokens: 10, completion_tokens: 5 }
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      return new Response(
        JSON.stringify({
          choices: [
            { message: { content: JSON.stringify({
              goal: "focus",
              summary: "Focus mode",
              actions: [
                { tool: "set_dnd", arguments: { enabled: true } },
                { tool: "notify", arguments: { message: "Focus mode on" } }
              ],
              remember: ["likes focus mode"]
            }) } }
          ],
          usage: { prompt_tokens: 100, completion_tokens: 20 }
        }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    };

    const result = await dispatchAgentCommand(store, { prompt: "focus mode on", deviceId: "sim-pixel-9" });
    assert.equal(result.kind, "agent");
    assert.equal(result.planSource, "model");
    assert.equal(result.command.status, "completed");
    assert.deepEqual(result.command.actions.map((a) => a.type), ["set_dnd", "notify"]);
    const memories = await store.listMemories();
    assert.equal(memories.length, 1);
    const traces = await store.listTraces();
    assert.ok(traces.length >= 1);
    assert.equal(traces.some((t) => t.model === "gpt-6-astra"), true);
  } finally {
    global.fetch = originalFetch;
    if (originalKey) process.env.OPENAI_API_KEY = originalKey;
    else delete process.env.OPENAI_API_KEY;
    delete process.env.JARVIS_LLM_SMART_MODEL;
  }
});

test("dispatchCommand routes novel requests to the agent when a model is configured", async t => {
  const store = fixture(t);
  const originalFetch = global.fetch;
  const originalKey = process.env.OPENAI_API_KEY;
  try {
    process.env.OPENAI_API_KEY = "sk-test";
    process.env.JARVIS_LLM_SMART_MODEL = "openai:gpt-6-astra";
    global.fetch = async () =>
      new Response(
        JSON.stringify({
          choices: [{ message: { content: JSON.stringify({ actions: [{ tool: "set_flashlight", arguments: { enabled: true } }] }) } }],
          usage: { prompt_tokens: 20, completion_tokens: 5 }
        }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    const result = await dispatchCommand(store, { prompt: "do something weird xyz", deviceId: "sim-pixel-9" });
    assert.equal(result.kind, "agent");
    assert.equal(result.command.actions[0].type, "set_flashlight");
  } finally {
    global.fetch = originalFetch;
    if (originalKey) process.env.OPENAI_API_KEY = originalKey;
    else delete process.env.OPENAI_API_KEY;
    delete process.env.JARVIS_LLM_SMART_MODEL;
  }
});

test("spending denial never queues a deterministic fallback action", async t => {
  const store = fixture(t);
  const keys = [
    "OPENAI_API_KEY", "JARVIS_LLM_SMART_MODEL", "JARVIS_REMOTE_LLM_ENABLED",
    "GEMINI_API_KEY", "GOOGLE_API_KEY", "GEMINI_FLASH_MODEL"
  ];
  const original = new Map(keys.map((key) => [key, process.env[key]]));
  try {
    process.env.OPENAI_API_KEY = "sk-test";
    process.env.JARVIS_LLM_SMART_MODEL = "openai:gpt-explicit";
    process.env.JARVIS_REMOTE_LLM_ENABLED = "false";
    delete process.env.GEMINI_API_KEY;
    delete process.env.GOOGLE_API_KEY;
    delete process.env.GEMINI_FLASH_MODEL;
    const fetcher = t.mock.method(globalThis, "fetch", async () => {
      throw new Error("network must not be reached");
    });
    await assert.rejects(
      dispatchCommand(store, { prompt: "do something weird xyz", deviceId: "sim-pixel-9" }),
      (error) => error?.name === "SpendingLimitError"
    );
    assert.equal((await store.listCommands()).length, 0);
    assert.equal(fetcher.mock.callCount(), 0);
  } finally {
    for (const [key, value] of original) {
      if (value === undefined) delete process.env[key];
      else process.env[key] = value;
    }
  }
});

test("Agent sensitive plans await approval instead of executing", async t => {
  const store = fixture(t);
  const originalFetch = global.fetch;
  const originalKey = process.env.OPENAI_API_KEY;
  try {
    process.env.OPENAI_API_KEY = "sk-test";
    process.env.JARVIS_LLM_SMART_MODEL = "openai:gpt-6-astra";
    global.fetch = async () =>
      new Response(
        JSON.stringify({
          choices: [
            { message: { content: JSON.stringify({
              actions: [{ tool: "send_message", arguments: { recipient: "Mom", message: "I am late" } }]
            }) } }
          ],
          usage: { prompt_tokens: 50, completion_tokens: 10 }
        }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    const result = await dispatchAgentCommand(store, { prompt: "message Mom I am late" });
    assert.equal(result.command.status, "awaiting_approval");
    assert.equal(result.command.actions[0].status, "awaiting_approval");
  } finally {
    global.fetch = originalFetch;
    if (originalKey) process.env.OPENAI_API_KEY = originalKey;
    else delete process.env.OPENAI_API_KEY;
    delete process.env.JARVIS_LLM_SMART_MODEL;
  }
});
