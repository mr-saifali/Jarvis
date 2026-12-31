import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { LocalJsonStore } from "../src/store.mjs";
import { routeAndExecute } from "../src/chat/action-router.mjs";
import { enableRemoteRequestsForTests } from "./remote-test-helper.mjs";

function fixture(t) {
  const dir = mkdtempSync(path.join(tmpdir(), "marcus-action-router-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return new LocalJsonStore(path.join(dir, "state.json"));
}

async function setup(t) {
  const store = fixture(t);
  await store.upsertDevice({
    id: "android-a",
    name: "Test phone",
    type: "android",
    online: true,
    telemetry: { battery: 80, unreadNotifications: 0, alarms: [] },
    capabilities: {}
  });
  return store;
}

function request(store, message) {
  return routeAndExecute(store, {
    message,
    deviceId: "android-a",
    device: { id: "android-a" },
    source: "device"
  });
}

test("chat suggestions use real persona and device briefing paths", async (t) => {
  const store = await setup(t);
  const capabilities = await request(store, "What can you do?");
  assert.equal(capabilities.direct, true);
  assert.equal(capabilities.actionResult.kind, "persona");
  assert.match(capabilities.reply, /documented ability areas/);

  const briefing = await request(store, "Aaj ki briefing");
  assert.equal(briefing.actionResult.kind, "briefing");
  assert.match(briefing.reply, /Battery: 80%/);
  assert.equal((await store.listCommands()).length, 0);
});

test("recurring and delayed chat requests create schedules, never immediate commands", async (t) => {
  const store = await setup(t);
  const daily = await request(store, "Every day at 08:00 notify me to drink water");
  assert.equal(daily.actionResult.kind, "schedule");
  assert.equal(daily.actionResult.task.cron_expr, "0 8 * * *");
  assert.equal(daily.actionResult.command, undefined);

  const natural = await request(store, "Remind me every day at 08:00 to drink water");
  assert.equal(natural.actionResult.kind, "schedule");
  assert.equal(natural.actionResult.task.cron_expr, "0 8 * * *");

  const before = Date.now();
  const delayed = await request(store, "In 30 minutes notify me to stretch");
  const after = Date.now();
  const runAt = new Date(delayed.actionResult.task.run_at).getTime();
  assert.equal(delayed.actionResult.task.schedule_type, "once");
  assert.equal(runAt >= before + 29 * 60_000 && runAt <= after + 31 * 60_000, true);
  assert.equal((await store.listTasks()).length, 3);
  assert.equal((await store.listCommands()).length, 0);
});

test("duplicate chat schedules are idempotent and unsafe schedules are rejected", async (t) => {
  const store = await setup(t);
  const prompt = "Every day at 08:00 notify me to drink water";
  await request(store, prompt);
  const duplicate = await request(store, prompt);
  assert.equal(duplicate.actionResult.duplicate, true);
  assert.match(duplicate.reply, /pehle se set hai/);
  assert.equal((await store.listTasks()).length, 1);

  const unsafe = await request(store, "Every day at 08:00 send sms to Mom saying hello");
  assert.match(unsafe.actionResult.error, /Sensitive automation/i);
  assert.equal((await store.listTasks()).length, 1);
  assert.equal((await store.listCommands()).length, 0);
});

test("device actions keep queued receipts and explain status in plain Hinglish", async (t) => {
  const store = await setup(t);
  const result = await request(store, "torch on");
  assert.equal(result.actionResult.kind, "command");
  assert.equal(result.actionResult.command.status, "queued");
  assert.equal(result.actionResult.command.device_id, "android-a");
  assert.equal(result.executed, false);
  assert.match(result.reply, /bhej diya|OK aate hi/);
  assert.doesNotMatch(result.reply, /Queued|Agent:|deterministic|Execution is not confirmed|step\(s\)|acknowledg/i);
  assert.doesNotMatch(result.reply, /it\.\./);
  assert.equal((await store.listCommands()).length, 1);
});

test("action replies name the actual steps without engineering jargon", async (t) => {
  const store = await setup(t);
  const result = await request(store, "volume 45 aur gana chalao");
  assert.equal(result.actionResult.command.status, "queued");
  assert.match(result.reply, /Volume|45/);
  assert.match(result.reply, /gana|play/i);
  assert.match(result.reply, /phone se/i);
  assert.doesNotMatch(result.reply, /Queued|Agent:|step\(s\)|acknowledg|deterministic|not confirmed/i);

  const next = await request(store, "volume 50 aur gana chalao");
  assert.notEqual(next.reply.split(" ")[0], result.reply.split(" ")[0]);
});

/** Opt this test in to a mocked Gemini; returns the request bodies it received. */
function mockGemini(t, part) {
  const keys = ["GEMINI_API_KEY", "GEMINI_FLASH_MODEL", "JARVIS_LLM_MODEL"];
  const original = keys.map((key) => process.env[key]);
  const restoreRemote = enableRemoteRequestsForTests();
  process.env.GEMINI_API_KEY = "dummy-test-key";
  process.env.GEMINI_FLASH_MODEL = "gemini-3.8-flash";
  process.env.JARVIS_LLM_MODEL = "google:gemini-3.8-flash";
  t.after(() => {
    restoreRemote();
    keys.forEach((key, index) => {
      if (original[index] === undefined) delete process.env[key];
      else process.env[key] = original[index];
    });
  });
  const bodies = [];
  t.mock.method(globalThis, "fetch", async (_url, options) => {
    bodies.push(JSON.parse(options.body));
    return new Response(JSON.stringify({
      candidates: [{ content: { role: "model", parts: [part] }, finishReason: "STOP" }],
      usageMetadata: { promptTokenCount: 20, candidatesTokenCount: 5 }
    }), { status: 200, headers: { "Content-Type": "application/json" } });
  });
  return bodies;
}

test("an unclear message gets its answer from a single model request", async (t) => {
  const store = await setup(t);
  const bodies = mockGemini(t, { text: "AutoCAD is a drafting tool, my lord." });
  const result = await request(store, "AutoCAD");
  assert.equal(bodies.length, 1);
  assert.equal(bodies[0].tools[0].functionDeclarations[0].name, "run_phone_command");
  assert.equal(result.reply, "AutoCAD is a drafting tool, my lord.");
  assert.equal(result.modelUsed, true);
  assert.equal((await store.listCommands()).length, 0);
});

test("the same single request can turn an unclear message into a phone command", async (t) => {
  const store = await setup(t);
  const bodies = mockGemini(t, {
    functionCall: { id: "call-1", name: "run_phone_command", args: { action: "turn on battery saver" } }
  });
  const result = await request(store, "battery saver laga do");
  assert.equal(bodies.length, 1);
  assert.equal(result.intent.type, "action");
  assert.equal(result.actionResult.kind, "command");
  // The command is planned from the user's own words, not the model's wording.
  assert.equal(result.actionResult.command.prompt, "battery saver laga do");
  assert.equal(result.executed, false);
  assert.equal((await store.listCommands()).length, 1);
});

test("an explicit memory request is saved instead of becoming a phone command", async (t) => {
  const store = await setup(t);
  const bodies = mockGemini(t, { text: "Noted, my lord." });
  const result = await request(store, "note that my car is parked at B2");
  assert.equal(bodies.length, 1);
  assert.equal(bodies[0].tools, undefined);
  assert.equal(result.reply, "Noted, my lord.");
  assert.match((await store.listMemories(10, "android-a"))[0].text, /car is parked at B2/i);
});


test("a chat request stays small: capped persona, history and memory", async (t) => {
  const store = await setup(t);
  const { remember } = await import("../src/memory/index.mjs");
  for (let i = 0; i < 8; i++) {
    await remember(store, {
      text: `Memory ${i}: ${"detail ".repeat(40)}`,
      source: "user",
      deviceId: "android-a",
      explicit: true,
      allowModel: false
    });
  }
  const history = [];
  for (let i = 0; i < 20; i++) {
    history.push({ role: "user", content: `Question ${i}: ${"padhai ".repeat(60)}` });
    history.push({ role: "assistant", content: `Answer ${i}: ${"jawab ".repeat(60)}` });
  }
  const session = await store.createSession({
    id: "chat_budget",
    device_id: "android-a",
    title: "budget",
    messages: history
  });
  const bodies = mockGemini(t, { text: "Chhota jawab, my lord." });
  await routeAndExecute(store, {
    sessionId: session.id,
    message: "to phir kya karun?",
    deviceId: "android-a",
    device: { id: "android-a" },
    source: "device"
  });
  assert.equal(bodies.length, 1);
  const body = bodies[0];
  const system = body.systemInstruction.parts.map((part) => part.text).join("\n");
  assert.ok(system.length <= 1_300, `system instruction too long: ${system.length} chars`);
  assert.ok(body.contents.length <= 7, `history not capped: ${body.contents.length} turns`);
  for (const content of body.contents) {
    assert.ok(content.parts[0].text.length <= 300, `history turn too long: ${content.parts[0].text.length} chars`);
  }
  // ~2.8k chars is roughly 700 tokens; the tool declaration is the only part
  // that must stay small on its own even when it is offered.
  assert.ok(JSON.stringify(body.tools || []).length <= 500, `tool declaration too long: ${JSON.stringify(body.tools || []).length} chars`);
  assert.ok(JSON.stringify(body).length <= 3_000, `chat payload regressed: ${JSON.stringify(body).length} chars`);
});
