import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { createApiHandler } from "../api/index.mjs";
import { LocalJsonStore } from "../src/store.mjs";
import { resetRouter } from "../src/llm/provider-router.mjs";
import { clearSpendingGuardCacheForTests, getSpendingGuard } from "../src/llm/spending-guard.mjs";
import { enableRemoteRequestsForTests } from "./remote-test-helper.mjs";

const restoreRemote = enableRemoteRequestsForTests({ JARVIS_REMOTE_LLM_ENABLED: "false" });
test.after(restoreRemote);
process.env.JARVIS_OPERATOR_TOKEN = "spending-operator";
process.env.JARVIS_DEVICE_TOKENS = JSON.stringify({ "spending-phone": "spending-device" });

function invoke(handler, { method = "GET", url, body = null, headers = {} }) {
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
        const text = Buffer.concat(chunks).toString() || "{}";
        try {
          let data = null;
          try { data = JSON.parse(text); } catch { /* SSE is returned as text */ }
          resolve({ status: this.statusCode, data, text });
        } catch (error) { reject(error); }
      }
    };
    Promise.resolve(handler(req, res)).catch(reject);
  });
}

function fixture(t) {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), "jarvis-spending-api-"));
  t.after(() => fs.rmSync(directory, { recursive: true, force: true }));
  const store = new LocalJsonStore(path.join(directory, "state.json"));
  return createApiHandler(() => store);
}

function operator() { return { authorization: "Bearer spending-operator" }; }
function device() { return { "x-jarvis-token": "spending-device" }; }

function explicitOpenAI() {
  process.env.OPENAI_API_KEY = "test-only-key";
  process.env.OPENAI_MODEL = "gpt-4o-mini";
  resetRouter();
  clearSpendingGuardCacheForTests();
}

test("HTTP model route returns 503 and never fetches while remote is default-denied", async (t) => {
  explicitOpenAI();
  const handler = fixture(t);
  const fetcher = t.mock.method(globalThis, "fetch", async () => {
    throw new Error("network must not be reached");
  });
  const result = await invoke(handler, {
    method: "POST",
    url: "/api/llm/chat",
    headers: operator(),
    body: { prompt: "hello", maxTokens: 32 }
  });
  assert.equal(result.status, 503);
  assert.equal(result.data.code, "REMOTE_LLM_DISABLED");
  assert.equal(fetcher.mock.callCount(), 0);
});

test("streaming model route returns 503 before SSE headers when spending is denied", async (t) => {
  explicitOpenAI();
  const handler = fixture(t);
  const fetcher = t.mock.method(globalThis, "fetch", async () => {
    throw new Error("network must not be reached");
  });
  const result = await invoke(handler, {
    method: "POST",
    url: "/api/llm/chat",
    headers: operator(),
    body: { prompt: "hello", stream: true, maxTokens: 32 }
  });
  assert.equal(result.status, 503);
  assert.equal(result.data.code, "REMOTE_LLM_DISABLED");
  assert.equal(result.text.includes("event: start"), false);
  assert.equal(fetcher.mock.callCount(), 0);
});

test("successful mocked SSE still streams chunks and settles usage", async (t) => {
  explicitOpenAI();
  process.env.JARVIS_REMOTE_LLM_ENABLED = "true";
  const handler = fixture(t);
  const encoder = new TextEncoder();
  const fetcher = t.mock.method(globalThis, "fetch", async () => new Response(new ReadableStream({
    start(controller) {
      controller.enqueue(encoder.encode('data: {"choices":[{"delta":{"content":"hi"}}]}\n\n'));
      controller.enqueue(encoder.encode('data: {"usage":{"prompt_tokens":4,"completion_tokens":3}}\n\n'));
      controller.enqueue(encoder.encode('data: [DONE]\n\n'));
      controller.close();
    }
  }), { status: 200, headers: { "Content-Type": "text/event-stream" } }));
  const result = await invoke(handler, {
    method: "POST",
    url: "/api/llm/chat",
    headers: operator(),
    body: { prompt: "hello", stream: true, maxTokens: 32 }
  });
  assert.equal(result.status, 200);
  assert.match(result.text, /event: start/);
  assert.match(result.text, /event: chunk/);
  assert.match(result.text, /event: done/);
  assert.match(result.text, /"content":"hi"/);
  assert.equal(fetcher.mock.callCount(), 1);
  const row = (await getSpendingGuard().ledger.snapshot()).requests[0];
  assert.equal(row.status, "completed");
  assert.equal(row.usageReported, true);
});

test("operator emergency stop blocks the next request and resume needs confirmation", async (t) => {
  explicitOpenAI();
  process.env.JARVIS_REMOTE_LLM_ENABLED = "true";
  const handler = fixture(t);
  const fetcher = t.mock.method(globalThis, "fetch", async () => {
    throw new Error("network must not be reached");
  });

  const forbidden = await invoke(handler, {
    method: "POST", url: "/api/spending/emergency-stop", headers: device(), body: { stop: true }
  });
  assert.equal(forbidden.status, 401);

  const stopped = await invoke(handler, {
    method: "POST", url: "/api/spending/emergency-stop", headers: operator(), body: { stop: true, reason: "test" }
  });
  assert.equal(stopped.status, 200);
  assert.equal(stopped.data.spending.emergencyStop, true);

  const blocked = await invoke(handler, {
    method: "POST", url: "/api/llm/chat", headers: operator(), body: { prompt: "hello", maxTokens: 32 }
  });
  assert.equal(blocked.status, 503);
  assert.equal(blocked.data.code, "SPENDING_EMERGENCY_STOP");
  assert.equal(fetcher.mock.callCount(), 0);

  const noConfirmation = await invoke(handler, {
    method: "POST", url: "/api/spending/emergency-stop", headers: operator(), body: { stop: false }
  });
  assert.equal(noConfirmation.status, 400);
  const resumed = await invoke(handler, {
    method: "POST", url: "/api/spending/emergency-stop", headers: operator(),
    body: { stop: false, confirm: "RESUME_REMOTE_SPENDING" }
  });
  assert.equal(resumed.status, 200);
  assert.equal(resumed.data.spending.emergencyStop, false);

  const status = await invoke(handler, { url: "/api/spending/status", headers: device() });
  assert.equal(status.status, 200);
  assert.equal(status.data.spending.emergencyStop, false);
  assert.equal(JSON.stringify(status.data).includes("apiKey"), false);
});
