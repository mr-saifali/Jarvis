import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { LocalJsonStore } from "../src/store.mjs";
import { verifyActions, verificationSummary } from "../src/agent/verify.mjs";
import { ModelUnavailable } from "../src/llm/index.mjs";
import { dispatchAgentCommand } from "../src/engine.mjs";
import { enableRemoteRequestsForTests } from "./remote-test-helper.mjs";

const restoreRemoteRequests = enableRemoteRequestsForTests();
test.after(restoreRemoteRequests);

function fixture(t) {
  const dir = mkdtempSync(path.join(tmpdir(), "marcus-verify-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return new LocalJsonStore(path.join(dir, "state.json"));
}

test("verifyActions confirms effects that telemetry can prove", () => {
  const device = {
    telemetry: {
      dnd: true,
      brightness: 30,
      volume: 0,
      activeApp: "WhatsApp",
      screenMessages: [{ text: "I am late" }]
    }
  };
  const v = verifyActions(device, [
    { type: "set_dnd", enabled: true },
    { type: "set_brightness", level: 30 },
    { type: "set_volume", mode: "mute" },
    { type: "send_message", message: "I am late" },
    { type: "make_call", recipient: "Mom" }
  ]);
  assert.equal(v.ok, true);
  assert.equal(v.failed, 0);
  assert.equal(v.verified, 4);
  assert.equal(v.unverifiable, 1); // make_call queue hota hai, telemetry me nahi dikhta
  assert.match(verificationSummary(v), /Verified 4\/4/);
});

test("verifyActions reports a mismatch instead of pretending success", () => {
  const v = verifyActions({ telemetry: { dnd: false } }, [{ type: "set_dnd", enabled: true }]);
  assert.equal(v.ok, false);
  assert.equal(v.failed, 1);
  assert.equal(v.checks[0].actual, false);
  assert.equal(v.checks[0].expected, true);
  assert.match(verificationSummary(v), /failed: set_dnd/);
});

test("Full agent chain: model plan → validate → execute → verify → ack", async t => {
  const store = fixture(t);
  const originalKey = process.env.OPENAI_API_KEY;
  process.env.OPENAI_API_KEY = "sk-test";
  t.after(() => {
    if (originalKey) process.env.OPENAI_API_KEY = originalKey;
    else delete process.env.OPENAI_API_KEY;
  });
  // Model ki jagah inject ki gai planner — plan schema wala hi output deta hai.
  const planner = async () => ({
    kind: "command",
    goal: "focus",
    summary: "Focus mode",
    explanation: "DND on, brightness low",
    actions: [
      { tool: "set_dnd", arguments: { enabled: true } },
      { tool: "set_brightness", arguments: { level: 30 } }
    ],
    remember: ["yaad rakho: focus mode pasand hai"],
    needsApproval: false,
    source: "model"
  });

  const result = await dispatchAgentCommand(store, {
    prompt: "focus mode on, brightness 30%",
    deviceId: "sim-pixel-9",
    planner
  });

  assert.equal(result.kind, "agent");
  assert.equal(result.planSource, "model");
  assert.equal(result.command.status, "completed");
  assert.equal(result.verification.ok, true);
  assert.equal(result.verification.verified, 2);
  assert.equal(result.command.verification.verified, 2);

  // Execute ke baad phone ki telemetry me asar pada
  const device = await store.getDevice("sim-pixel-9");
  assert.equal(device.telemetry.dnd, true);
  assert.equal(device.telemetry.brightness, 30);

  // Memory bhi likhi gayi
  const memories = await store.listMemories();
  assert.equal(memories.length, 1);
  assert.match(memories[0].text, /focus mode/i);
});

test("Provider outage: model fail ho to deterministic plan se kaam rukta nahi", async t => {
  const store = fixture(t);
  const originalKey = process.env.OPENAI_API_KEY;
  process.env.OPENAI_API_KEY = "sk-test";
  t.after(() => {
    if (originalKey) process.env.OPENAI_API_KEY = originalKey;
    else delete process.env.OPENAI_API_KEY;
  });
  const failingPlanner = async () => {
    throw new ModelUnavailable("provider down");
  };
  // Novel request ka deterministic plan hamesha "Execute intent:" fallback hota hai.
  const deterministic = {
    kind: "command",
    summary: "DND on",
    actions: [{ type: "set_dnd", label: "Execute intent: DND on", enabled: true }]
  };

  const result = await dispatchAgentCommand(store, {
    prompt: "DND on",
    deviceId: "sim-pixel-9",
    planner: failingPlanner,
    deterministic
  });

  assert.equal(result.planSource, "fallback");
  assert.match(result.planError, /provider down/);
  assert.equal(result.command.status, "completed");
  assert.equal(result.command.actions[0].type, "set_dnd");
  const device = await store.getDevice("sim-pixel-9");
  assert.equal(device.telemetry.dnd, true);
});

test("Bina model aur bina deterministic plan ke agent saaf jawaab deta hai", async t => {
  const store = fixture(t);
  const originalKey = process.env.OPENAI_API_KEY;
  process.env.OPENAI_API_KEY = "sk-test";
  t.after(() => {
    if (originalKey) process.env.OPENAI_API_KEY = originalKey;
    else delete process.env.OPENAI_API_KEY;
  });
  await assert.rejects(
    () => dispatchAgentCommand(store, { prompt: "kuch karo", planner: async () => { throw new ModelUnavailable("down"); } }),
    /down/
  );
});
