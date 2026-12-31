import test from "node:test";
import assert from "node:assert/strict";
import { LocalJsonStore } from "../src/store.mjs";
import { ALL_TOOLS } from "../src/harness/tools.mjs";
import { runHarness } from "../src/harness/index.mjs";
import {
  PACK_CATALOG, PACK_BY_ID, packSystem, activeToolsFor,
  deterministicPackHints, resolvePacks, MAX_LOADED_PACKS
} from "../src/harness/packs.mjs";

const baseEnv = () => ({
  ARENA_API_KEY: "dummy", ARENA_MODEL: "arena-auto",
  JARVIS_REMOTE_LLM_ENABLED: "true", JARVIS_REMOTE_HARD_CAPS: "true",
  JARVIS_REMOTE_REQUEST_LIMIT_DAY: "100", JARVIS_REMOTE_REQUEST_LIMIT_MONTH: "1000",
  JARVIS_REMOTE_USD_LIMIT_REQUEST: "0.50", JARVIS_REMOTE_USD_LIMIT_DAY: "0.50",
  JARVIS_REMOTE_USD_LIMIT_MONTH: "10",
  JARVIS_REMOTE_TOKEN_LIMIT_DAY: "250000", JARVIS_REMOTE_TOKEN_LIMIT_MONTH: "2000000",
  JARVIS_SPENDING_LEDGER_PATH: `/tmp/packs-ledger-${Date.now()}-${Math.random().toString(36).slice(2)}.json`
});

function tmp() {
  return new LocalJsonStore(`/tmp/packs-store-${Date.now()}-${Math.random().toString(36).slice(2)}.json`);
}

function stubArena(replies) {
  const realFetch = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (url, opts) => {
    const body = JSON.parse(opts.body);
    calls.push({ url: String(url), body, bytes: opts.body.length });
    const reply = replies.shift() || { text: "Ho gaya.", calls: [] };
    return Response.json({
      id: "chatcmpl_test", model: "arena-router",
      choices: [{ index: 0, finish_reason: "stop", message: {
        role: "assistant", content: reply.text || "",
        ...(reply.calls ? { tool_calls: reply.calls.map((c, i) => ({ id: c.id || `call_${i}`, type: "function", function: { name: c.name, arguments: JSON.stringify(c.args || {}) } })) } : {})
      } }],
      usage: { prompt_tokens: Math.round(body.messages.reduce((s, m) => s + JSON.stringify(m.content).length, 0) / 4) + Math.round(JSON.stringify(body.tools || []).length / 4), completion_tokens: 20 }
    });
  };
  return { calls, restore: () => { globalThis.fetch = realFetch; } };
}

test("catalog covers every harness tool and stays tiny", () => {
  const ids = PACK_CATALOG.map((p) => p.id);
  assert.equal(new Set(ids).size, ids.length);
  assert.ok(ids.length >= 15);
  const allPacked = new Set(PACK_CATALOG.flatMap((p) => p.tools));
  // Every domain tool is reachable through exactly one pack.
  assert.equal(allPacked.size, ALL_TOOLS.length);
  for (const t of ALL_TOOLS) assert.ok(allPacked.has(t.name), `tool missing from packs: ${t.name}`);
  assert.ok(packSystem({ language: "Hinglish" }).length < 1_800);
  assert.equal(activeToolsFor([]).length, 1);
  assert.equal(activeToolsFor([])[0].name, "fetch_packs");
});

test("generic prompt sends only intro + catalog + fetch_packs, then loads requested pack", async () => {
  const store = tmp();
  const stub = stubArena([
    { calls: [{ name: "fetch_packs", args: { packs: "memory, ask" } }] },
    { text: "Sir, aap Diemenu bana rahe hain." }
  ]);
  try {
    const res = await runHarness({ goal: "batao tum kaise kaam karte ho", store, env: baseEnv() });
    assert.equal(res.status, "done");
    assert.equal(stub.calls.length, 2);
    const first = stub.calls[0].body;
    assert.equal(first.tools.length, 1);
    assert.equal(first.tools[0].function.name, "fetch_packs");
    assert.match(first.messages[0].content, /Available data packs/);
    assert.ok(first.messages[0].content.length < 1_800);
    assert.ok(stub.calls[0].bytes < 2_600, `lean first call too big: ${stub.calls[0].bytes}`);

    const toolOut = stub.calls[1].body.messages.find((m) => m.role === "tool")?.content || "";
    assert.match(toolOut, /PACK memory/);
    assert.match(toolOut, /unlocked tools: remember, recall_memory/);
    const secondTools = stub.calls[1].body.tools.map((t) => t.function.name);
    assert.ok(secondTools.includes("recall_memory"));
    assert.ok(!secondTools.includes("browser_workflow"));
    assert.ok(!secondTools.includes("github_push"));
    assert.deepEqual(res.state.loadedPacks, ["memory", "ask"]);
  } finally { stub.restore(); }
});

test("deterministic pre-match loads the small pack on turn 1 with no extra round", async () => {
  const store = tmp();
  assert.deepEqual(deterministicPackHints("translate good morning to hindi"), ["web_quick"]);
  const stub = stubArena([{ text: "Sir, 'Good morning' ka Hindi: 'Suprabhat'." }]);
  try {
    const res = await runHarness({ goal: "translate good morning to hindi", store, env: baseEnv() });
    assert.equal(res.status, "done");
    assert.equal(stub.calls.length, 1);
    const tools = stub.calls[0].body.tools.map((t) => t.function.name);
    assert.ok(tools.includes("weather"));
    assert.ok(!tools.includes("github_push"));
    assert.ok(stub.calls[0].bytes < 4_000, `pre-matched call should stay small: ${stub.calls[0].bytes}`);
    assert.ok(res.roi.tokens < 1_200, `tokens should be far below legacy ~10,300: ${res.roi.tokens}`);
  } finally { stub.restore(); }
});

test("unknown pack ids are rejected honestly and loaded packs stay bounded", async () => {
  const store = tmp();
  const resolved = await resolvePacks(["evil_pack", "roi", "browser", "profile", "github", "phone_comm", "dev"], {
    store, env: baseEnv(), loaded: [], goal: ""
  });
  assert.deepEqual(resolved.unknown, ["evil_pack"]);
  assert.ok(resolved.loaded.length <= MAX_LOADED_PACKS);
  assert.ok(resolved.packs.every((p) => PACK_BY_ID.has(p.id)));
});

test("JARVIS_DATA_PACKS=false restores legacy full charter + 79 tools", async () => {
  const store = tmp();
  const stub = stubArena([{ text: "Theek hai." }]);
  try {
    await runHarness({ goal: "hello", store, env: { ...baseEnv(), JARVIS_DATA_PACKS: "false" } });
    assert.equal(stub.calls.length, 1);
    assert.equal(stub.calls[0].body.tools.length, 79);
    assert.match(stub.calls[0].body.messages[0].content, /I AM SAIF/);
    assert.ok(stub.calls[0].bytes > 40_000);
  } finally { stub.restore(); }
});
