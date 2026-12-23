import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { LocalJsonStore } from "../src/store.mjs";
import { createApiHandler } from "../api/index.mjs";
import { isNoiseNotification, purgeExpiredNotifications } from "../src/notification-filter.mjs";

function invokeHandler(handler, { method = "GET", url = "/api/health", headers = {authorization:"Bearer test-operator"}, body = null }) {
  return new Promise((resolve, reject) => {
    const payload = body !== null ? JSON.stringify(body) : "";
    const req = {
      method,
      url,
      headers: {
        "content-type": "application/json",
        ...headers
      },
      body: body ?? undefined,
      async *[Symbol.asyncIterator]() {
        if (payload) yield Buffer.from(payload);
      }
    };

    const resHeaders = {};
    const chunks = [];
    const res = {
      statusCode: 200,
      setHeader(k, v) {
        resHeaders[k.toLowerCase()] = v;
      },
      end(chunk) {
        if (chunk) chunks.push(typeof chunk === "string" ? Buffer.from(chunk) : chunk);
        const text = Buffer.concat(chunks).toString("utf8");
        try {
          resolve({ status: this.statusCode, headers: resHeaders, data: text ? JSON.parse(text) : null });
        } catch (err) {
          reject(err);
        }
      }
    };

    Promise.resolve(handler(req, res)).catch(reject);
  });
}

test("system, Spotify and status lines are noise; real messages are not", () => {
  for (const noise of [
    { app: "android", sender: "1 device is connected to your mobile data hotspot." },
    { app: "Spotify", sender: "Song", text: "Artist" },
    { app: "systemui", sender: "Charging" },
    { app: "SMS", sender: "Notification", text: "Messages is doing work in the background" },
    { app: "WhatsApp", sender: "WhatsApp", text: "5 messages from 2 chats" },
    { app: "Gmail", sender: "Syncing new emails" }
  ]) assert.equal(isNoiseNotification(noise), true, JSON.stringify(noise));
  for (const real of [
    { app: "WhatsApp", sender: "Nani", text: "Missed voice call" },
    { app: "WhatsApp", sender: "Nani", text: "2 messages" },
    { app: "android", packageName: "com.linkedin.android", sender: "LinkedIn", text: "New message" },
    { app: "SMS", sender: "JB-JIOINF-S", text: "Plan expires today." }
  ]) assert.equal(isNoiseNotification(real), false, JSON.stringify(real));
});

test("ingestion skips noise and repeats, and never copies message text into logs", async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "marcus-notif-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const previous = process.env.JARVIS_OPERATOR_TOKEN;
  process.env.JARVIS_OPERATOR_TOKEN = "test-operator";
  t.after(() => { if (previous === undefined) delete process.env.JARVIS_OPERATOR_TOKEN; else process.env.JARVIS_OPERATOR_TOKEN = previous; });
  const store = new LocalJsonStore(path.join(dir, "db"));
  const handler = createApiHandler(() => store);
  const post = (body) => invokeHandler(handler, {
    url: "/api/notifications", method: "POST",
    headers: { authorization: "Bearer test-operator" },
    body: { deviceId: "sim-pixel-9", ...body }
  });
  const message = { app: "WhatsApp", sender: "Nani", text: "private words" };
  assert.equal((await post(message)).data.skipped, undefined);
  assert.equal((await post(message)).data.skipped, "duplicate");
  assert.equal((await post({ app: "Spotify", sender: "Song", text: "Artist" })).data.skipped, "noise");
  assert.equal((await post({ ...message, text: "another" })).data.skipped, undefined);
  const stored = await store.listNotifications(50);
  assert.equal(stored.filter((n) => n.sender === "Nani").length, 2);
  assert.equal(stored.some((n) => n.app === "Spotify"), false);
  assert.equal((await store.listLogs(100)).some((l) => l.message.includes("private words")), false);
});

test("cleanup removes only entries older than seven days, at most hourly", async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "marcus-purge-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const store = new LocalJsonStore(path.join(dir, "db"));
  const now = Date.now();
  const ago = (days) => new Date(now - days * 86_400_000).toISOString();
  await store.createNotification({ id: "old", received_at: ago(8) });
  await store.createNotification({ id: "new", received_at: ago(6) });
  assert.equal(await purgeExpiredNotifications(store, now), true);
  const ids = (await store.listNotifications(50)).map((n) => n.id);
  assert.equal(ids.includes("old"), false);
  assert.equal(ids.includes("new"), true);
  assert.equal(await purgeExpiredNotifications(store, now + 60_000), false);
});
