import test from "node:test";
import assert from "node:assert/strict";
import { LocalJsonStore } from "../src/store.mjs";
import { runHarness } from "../src/harness/index.mjs";
import { localAnswer, istParts } from "../src/harness/local-answers.mjs";
import { recordModelUsage } from "../src/harness/roi.mjs";
import { packSystem } from "../src/harness/packs.mjs";

const env = (extra = {}) => ({
  ARENA_API_KEY: "dummy", ARENA_MODEL: "arena-auto",
  JARVIS_REMOTE_LLM_ENABLED: "true", JARVIS_REMOTE_HARD_CAPS: "true",
  JARVIS_REMOTE_REQUEST_LIMIT_DAY: "100", JARVIS_REMOTE_REQUEST_LIMIT_MONTH: "1000",
  JARVIS_REMOTE_USD_LIMIT_REQUEST: "0.50", JARVIS_REMOTE_USD_LIMIT_DAY: "0.50",
  JARVIS_REMOTE_USD_LIMIT_MONTH: "10",
  JARVIS_REMOTE_TOKEN_LIMIT_DAY: "250000", JARVIS_REMOTE_TOKEN_LIMIT_MONTH: "2000000",
  JARVIS_SPENDING_LEDGER_PATH: `/tmp/lc-ledger-${Date.now()}-${Math.random().toString(36).slice(2)}.json`,
  ...extra
});
const tmp = () => new LocalJsonStore(`/tmp/lc-store-${Date.now()}-${Math.random().toString(36).slice(2)}.json`);

function stubFetch(handler) {
  const real = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (url, opts) => { calls.push({ url: String(url), body: opts?.body ? JSON.parse(opts.body) : null }); return handler(String(url), opts, calls.length); };
  return { calls, restore: () => { globalThis.fetch = real; } };
}

const arenaReply = (body, extra = {}) => Response.json({
  id: "chatcmpl_cache", model: "arena-router",
  choices: [{ index: 0, finish_reason: "stop", message: { role: "assistant", content: "Theek hai." } }],
  usage: {
    prompt_tokens: Math.round(JSON.stringify(body.messages).length / 4),
    completion_tokens: 12,
    prompt_tokens_details: { cached_tokens: extra.cachedTokens || 0 }
  }
}, { status: extra.status || 200 });

test("local facts answer time/day/tomorrow with zero model calls", async () => {
  const store = tmp();
  const fixed = new Date("2026-12-31T14:30:00+05:30");
  const today = istParts(new Date());
  const tomorrow = istParts(new Date(Date.now() + 86_400_000));
  const stub = stubFetch(() => { throw new Error("Arena must NOT be called for local facts"); });
  try {
    for (const [goal, kind, needle] of [
      ["kitne baje hua", "time", "IST"],
      ["aaj kaun sa din hai", "day", today.weekday],
      ["kal kaun sa din hai", "tomorrow", tomorrow.weekday]
    ]) {
      const r = await runHarness({ goal, store, env: env(), transcript: [], state: {}, phone: {}, language: "Hinglish" });
      assert.equal(r.status, "done");
      assert.equal(r.local, true);
      assert.equal(r.localKind, kind);
      assert.equal(r.tokens, 0);
      assert.equal(r.usd, 0);
      assert.match(r.reply, new RegExp(needle));
      assert.equal(r.roi.usd, 0);
    }
    assert.equal(stub.calls.length, 0);
    assert.equal(istParts(fixed).weekday, "Thursday");
    assert.equal((await localAnswer("weather batao aur email bhejo", { env: env() })), null);
  } finally { stub.restore(); }
});

test("weather uses free Open-Meteo deterministically without Arena tokens", async () => {
  const store = tmp();
  const stub = stubFetch((url) => {
    if (url.includes("geocoding-api.open-meteo.com")) return Response.json({ results: [{ latitude: 25.59, longitude: 85.13 }] });
    if (url.includes("api.open-meteo.com")) return Response.json({
      current: { temperature_2m: 26.4, apparent_temperature: 27.1, relative_humidity_2m: 58, weather_code: 1, wind_speed_10m: 9 },
      daily: { time: ["2026-12-31"], temperature_2m_max: [29], temperature_2m_min: [17], weather_code: [1], precipitation_probability_max: [5] }
    });
    throw new Error("Arena must NOT be called for weather");
  });
  try {
    const r = await runHarness({ goal: "aaj ka weather batao", store, env: env(), transcript: [], state: {}, phone: {}, language: "Hinglish" });
    assert.equal(r.local, true);
    assert.equal(r.localKind, "weather");
    assert.equal(r.tokens, 0);
    assert.equal(stub.calls.length, 2);
    assert.match(r.reply, /26\.4°C/);
    assert.match(r.reply, /Open-Meteo/);
  } finally { stub.restore(); }
});

test("Arena prompt cache: static prefix stays byte-identical and cache_control is sent", async () => {
  const store = tmp();
  const bodies = [];
  const stub = stubFetch((url, opts) => {
    const body = JSON.parse(opts.body);
    bodies.push(body);
    return arenaReply(body, { cachedTokens: bodies.length > 1 ? 240 : 0 });
  });
  try {
    const cfg = env();
    const a = await runHarness({ goal: "batao tum kaise kaam karte ho", store, env: cfg, transcript: [], state: {}, phone: {}, language: "Hinglish" });
    const b = await runHarness({ goal: "batao tum kaise kaam karte ho", store, env: cfg, transcript: [], state: {}, phone: {}, language: "Hinglish" });
    assert.equal(a.status, "done");
    assert.equal(b.status, "done");
    assert.equal(bodies.length, 2);
    assert.equal(bodies[0].cache_control?.type, "ephemeral");
    assert.equal(bodies[0].messages[0].content, bodies[1].messages[0].content);
    assert.equal(bodies[0].messages[0].content, packSystem({ language: "Hinglish", loaded: [] }));
    assert.ok(!bodies[0].messages[0].content.includes("Now:"));
    assert.match(bodies[0].messages[1].content, /^\[IST now: /);
    assert.ok(bodies[0].tools.length <= 2);
  } finally { stub.restore(); }
});

test("cache_control 422 falls back cleanly and cache hits are recorded in usage", async () => {
  const store = tmp();
  const attempts = [];
  const stub = stubFetch((url, opts) => {
    const body = JSON.parse(opts.body);
    attempts.push(body);
    if (body.cache_control && attempts.length === 1) return new Response(JSON.stringify({ error: { message: "unknown field cache_control" } }), { status: 422 });
    return arenaReply(body, { cachedTokens: 300 });
  });
  try {
    const cfg = env();
    const r = await runHarness({ goal: "batao tum kaise kaam karte ho", store, env: cfg, transcript: [], state: {}, phone: {}, language: "Hinglish" });
    assert.equal(r.status, "done");
    assert.equal(attempts.length, 2);
    assert.equal(attempts[0].cache_control?.type, "ephemeral");
    assert.equal(attempts[1].cache_control, undefined);
    // Harness run itself already recorded 300 cached tokens; one more call adds another 300.
    await recordModelUsage(store, { provider: "arena", model: "arena-auto", usage: { input: 726, output: 20, cacheRead: 300 }, env: cfg });
    const usage = (await store.getSettings()).arenaUsage;
    assert.equal(usage.cacheReadTokens, 600);
    assert.equal(usage.cachedCalls, 2);
  } finally { stub.restore(); }
});
