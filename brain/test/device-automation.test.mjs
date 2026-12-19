import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { LocalJsonStore } from "../src/store.mjs";
import {
  createDeviceAutomation,
  listDeviceAutomations,
  setDeviceAutomationEnabled,
  deleteDeviceAutomation
} from "../src/device-automation.mjs";

function fixture(t) {
  const dir = mkdtempSync(path.join(tmpdir(), "marcus-device-automation-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return new LocalJsonStore(path.join(dir, "state.json"));
}

async function phone(store, id) {
  await store.upsertDevice({ id, name: id, type: "android", online: true });
}

test("device schedules are exact-time, idempotent and isolated by owner", async (t) => {
  const store = fixture(t);
  await phone(store, "android-a");
  await phone(store, "android-b");
  const request = {
    prompt: "Every day at 08:00 notify me to drink water",
    deviceId: "android-a",
    now: new Date("2026-12-19T12:00:00Z")
  };
  const created = await createDeviceAutomation(store, request);
  assert.equal(created.kind, "schedule");
  assert.equal(created.task.cron_expr, "0 8 * * *");
  assert.equal(created.task.enabled, true);

  const duplicate = await createDeviceAutomation(store, request);
  assert.equal(duplicate.duplicate, true);
  assert.equal((await store.listTasks()).length, 1);

  const other = await createDeviceAutomation(store, {
    prompt: "In 30 minutes notify me to stretch",
    deviceId: "android-b",
    now: new Date("2026-12-19T12:00:00Z")
  });
  assert.equal((await listDeviceAutomations(store, "android-a")).tasks.length, 1);
  assert.equal((await listDeviceAutomations(store, "android-b")).tasks.length, 1);

  await assert.rejects(
    setDeviceAutomationEnabled(store, {
      deviceId: "android-b", id: created.task.id, kind: "task", enabled: false
    }),
    (error) => error.status === 404
  );
  await assert.rejects(
    deleteDeviceAutomation(store, { deviceId: "android-b", id: created.task.id, kind: "task" }),
    (error) => error.status === 404
  );
  assert.equal((await store.getTask(created.task.id)).enabled, true);

  await setDeviceAutomationEnabled(store, {
    deviceId: "android-a", id: created.task.id, kind: "task", enabled: false
  });
  assert.equal((await store.getTask(created.task.id)).enabled, false);
  await deleteDeviceAutomation(store, { deviceId: "android-a", id: created.task.id, kind: "task" });
  assert.equal(await store.getTask(created.task.id), null);
  assert.equal((await store.getTask(other.task.id)).target_device_id, "android-b");
});

test("invalid times, sensitive actions and preset bypasses create nothing", async (t) => {
  const store = fixture(t);
  await phone(store, "android-a");
  for (const prompt of [
    "Every day at 99:99 notify me to drink water",
    "Every day at 08:00 send sms to Mom saying hello",
    "enable automation morning-digest"
  ]) {
    await assert.rejects(
      createDeviceAutomation(store, { prompt, deviceId: "android-a" }),
      (error) => error.status === 400 || error.status === 403
    );
  }
  assert.equal((await store.listTasks()).length, 0);
  assert.equal((await store.listRules()).length, 0);
});
