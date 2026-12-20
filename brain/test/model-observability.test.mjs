import test from "node:test";
import assert from "node:assert/strict";
import { safeErrorDetail, traceCall } from "../src/llm/tracing.mjs";
import { SupabaseRestStore } from "../src/store.mjs";

const trace = () => ({
  id: "trace_test",
  session_id: "chat_test",
  route: "chat",
  task: "chat",
  provider: "google",
  model: "gemini-3.8-flash",
  input_tokens: 10,
  output_tokens: 5,
  cache_read_tokens: 0,
  cost_usd: 0.0001,
  cost_estimate: "must-not-be-sent-to-supabase",
  latency_ms: 25,
  prompt_hash: "0123456789abcdef",
  tool_calls: [],
  error: null,
  created_at: new Date().toISOString(),
  apiKey: "must-not-be-sent-to-supabase"
});

test("model error diagnostics preserve the reason and redact credentials", () => {
  const exposedKey = `AIza${"123456789012345678901234567890123456"}`;
  const detail = safeErrorDetail(Object.assign(
    new Error(`Google 429 api_key=${exposedKey} token=secret-value`),
    { code: "RATE_LIMITED" }
  ));
  assert.match(detail, /^\[RATE_LIMITED\] Google 429/);
  assert.match(detail, /api_key=\[redacted\]/);
  assert.match(detail, /token=\[redacted\]/);
  assert.equal(detail.includes(exposedKey), false);
  assert.equal(detail.includes("secret-value"), false);
});

test("trace persistence failures are logged instead of disappearing silently", async () => {
  const logs = [];
  const store = {
    async addTrace() { throw new Error("Supabase POST jarvis_traces failed (400): bad column"); },
    async addLog(...args) { logs.push(args); }
  };
  const record = await traceCall({
    store,
    route: "chat",
    task: "chat",
    provider: "google",
    model: "gemini-3.8-flash",
    error: Object.assign(new Error("Google 429: quota exceeded"), { code: "RATE_LIMITED" })
  });
  assert.match(record.error, /RATE_LIMITED/);
  assert.match(record.error, /quota exceeded/);
  assert.equal(Object.hasOwn(record, "cost_estimate"), false);
  assert.equal(logs.length, 1);
  assert.equal(logs[0][0], "warn");
  assert.equal(logs[0][1], "llm");
  assert.match(logs[0][2], /Model trace save failed/);
  assert.match(logs[0][2], /bad column/);
});

test("Supabase trace inserts whitelist deployed columns and omit unknown fields", async (t) => {
  let payload;
  t.mock.method(globalThis, "fetch", async (_url, options) => {
    payload = JSON.parse(options.body);
    return new Response(JSON.stringify([payload]), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    });
  });
  const store = new SupabaseRestStore("https://example.supabase.co", "dummy-key");
  const saved = await store.addTrace(trace());
  assert.deepEqual(Object.keys(payload).sort(), [
    "cache_read_tokens", "cost_usd", "created_at", "error", "id", "input_tokens",
    "latency_ms", "model", "output_tokens", "prompt_hash", "provider", "route",
    "session_id", "task", "tool_calls"
  ].sort());
  assert.equal(Object.hasOwn(payload, "cost_estimate"), false);
  assert.equal(Object.hasOwn(payload, "apiKey"), false);
  assert.deepEqual(saved, payload);
});

test("Supabase trace HTTP errors reach the caller for diagnostic logging", async (t) => {
  t.mock.method(globalThis, "fetch", async () => new Response("unknown column", { status: 400 }));
  const store = new SupabaseRestStore("https://example.supabase.co", "dummy-key");
  await assert.rejects(store.addTrace(trace()), /Supabase POST jarvis_traces failed \(400\): unknown column/);
});
