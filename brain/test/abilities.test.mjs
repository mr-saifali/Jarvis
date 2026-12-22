import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { LocalJsonStore } from "../src/store.mjs";
import { routeAndExecute } from "../src/chat/action-router.mjs";
import { enableRemoteRequestsForTests } from "./remote-test-helper.mjs";

function fixture(t) {
  const dir = mkdtempSync(path.join(tmpdir(), "marcus-abilities-"));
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
    telemetry: { battery: 62, charging: false, wifi: "WIFI" },
    capabilities: {}
  });
  return store;
}

/** Runs one message and counts model requests, so a phrase that needs the model is visible. */
function instrument(t, store) {
  const restoreRemote = enableRemoteRequestsForTests();
  const keys = ["GEMINI_API_KEY", "GEMINI_FLASH_MODEL", "JARVIS_LLM_MODEL"];
  const original = keys.map((key) => process.env[key]);
  process.env.GEMINI_API_KEY = "dummy-test-key";
  process.env.GEMINI_FLASH_MODEL = "gemini-3.5-flash-lite";
  process.env.JARVIS_LLM_MODEL = "google:gemini-3.5-flash-lite";
  const calls = [];
  t.mock.method(globalThis, "fetch", async (_url, options) => {
    calls.push(options?.body ? JSON.parse(options.body) : null);
    return new Response(JSON.stringify({
      candidates: [{ content: { role: "model", parts: [{ text: "Jawab, my lord." }] }, finishReason: "STOP" }],
      usageMetadata: { promptTokenCount: 300, candidatesTokenCount: 20 }
    }), { status: 200, headers: { "Content-Type": "application/json" } });
  });
  t.after(() => {
    restoreRemote();
    keys.forEach((key, index) => {
      if (original[index] === undefined) delete process.env[key];
      else process.env[key] = original[index];
    });
  });
  return async (message) => {
    calls.length = 0;
    const result = await routeAndExecute(store, {
      message,
      deviceId: "android-a",
      device: { id: "android-a" },
      source: "device"
    });
    const actions = result.actionResult?.actions || result.actionResult?.command?.actions || [];
    return { result, actions, modelCalls: calls.length };
  };
}

const PHONE_ABILITIES = [
  ["phone mute karo", "set_volume", { mode: "mute" }],
  ["awaz band karo", "set_volume", { mode: "mute" }],
  ["awaz chalu karo", "set_volume", { mode: "unmute" }],
  ["vibrate mode karo", "set_volume", { mode: "vibrate" }],
  ["volume 40%", "set_volume", { mode: "level", level: 40 }],
  ["gaana chalao", "media_control", { command: "play" }],
  ["music roko", "media_control", { command: "pause" }],
  ["agla gaana", "media_control", { command: "next" }],
  ["pichla song", "media_control", { command: "previous" }],
  ["quick settings kholo", "open_quick_settings", {}],
  ["notification panel kholo", "open_notifications", {}],
  ["home jao", "navigate_home", {}],
  ["back jao", "navigate_back", {}],
  ["torch jalao", "set_flashlight", { enabled: true }],
  ["torch bujhao", "set_flashlight", { enabled: false }],
  ["screenshot lo", "take_screenshot", {}],
  ["ek photo lo", "take_photo", { camera: "front" }],
  ["click a photo from back camera", "take_photo", { camera: "back" }],
  ["phone bajao", "ring_phone", {}],
  ["lock karo", "lock_screen", {}],
  ["dnd on", "set_dnd", { enabled: true }],
  ["wifi ki setting kholo", "open_settings", { panel: "wifi" }],
  ["bluetooth settings kholo", "open_settings", { panel: "bluetooth" }],
  ["awaz ki settings kholo", "open_settings", { panel: "sound" }],
  ["battery settings kholo", "open_settings", { panel: "battery" }],
  ["alarm lagao 7 baje", "set_alarm", { time: "07:00" }],
  ["timer lagao 5 minute", "set_timer", { seconds: 300 }],
  ["call mom", "make_call", { recipient: "mom" }]
];

test("phone abilities are planned locally, without spending a model request", async (t) => {
  const store = await setup(t);
  const run = instrument(t, store);
  for (const [phrase, type, fields] of PHONE_ABILITIES) {
    const { actions, modelCalls } = await run(phrase);
    const match = actions.find((action) => action.type === type);
    assert.ok(match, `${phrase}: expected a ${type} action, got ${actions.map((a) => a.type).join(", ") || "none"}`);
    assert.equal(modelCalls, 0, `${phrase}: should not call the model`);
    for (const [key, value] of Object.entries(fields)) {
      assert.deepEqual(match[key], value, `${phrase}: ${key}`);
    }
  }
});

test("a mute request is never mistaken for a phone call", async (t) => {
  const store = await setup(t);
  const run = instrument(t, store);
  const { actions } = await run("phone mute karo");
  assert.equal(actions.some((action) => action.type === "make_call"), false);
  const clipboard = await run("clipboard me daalo meeting 5 baje");
  const copy = clipboard.actions.find((action) => action.type === "copy_clipboard");
  assert.equal(copy.text, "meeting 5 baje");
});

test("a real question still goes to the model exactly once", async (t) => {
  const store = await setup(t);
  const run = instrument(t, store);
  const { result, modelCalls } = await run("AutoCAD ke baare me batao");
  assert.equal(modelCalls, 1);
  assert.equal(result.modelUsed, true);
});
