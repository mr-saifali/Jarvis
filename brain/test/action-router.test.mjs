import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { LocalJsonStore } from "../src/store.mjs";
import { routeAndExecute } from "../src/chat/action-router.mjs";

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
  assert.match(duplicate.reply, /Existing schedule/);
  assert.equal((await store.listTasks()).length, 1);

  const unsafe = await request(store, "Every day at 08:00 send sms to Mom saying hello");
  assert.match(unsafe.actionResult.error, /Sensitive automation/i);
  assert.equal((await store.listTasks()).length, 1);
  assert.equal((await store.listCommands()).length, 0);
});

test("device actions retain queued receipts and honest execution language", async (t) => {
  const store = await setup(t);
  const result = await request(store, "torch on");
  assert.equal(result.actionResult.kind, "command");
  assert.equal(result.actionResult.command.status, "queued");
  assert.equal(result.actionResult.command.device_id, "android-a");
  assert.equal(result.executed, false);
  assert.match(result.reply, /not confirmed|acknowledges/i);
  assert.doesNotMatch(result.reply, /it\.\./);
  assert.equal((await store.listCommands()).length, 1);
});
