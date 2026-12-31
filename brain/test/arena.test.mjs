import test from "node:test";
import assert from "node:assert/strict";
import path from "node:path";
import os from "node:os";
import { configuredProviders } from "../src/harness/providers.mjs";
import { harnessReadiness } from "../src/harness/readiness.mjs";
import { spendingHint } from "../src/harness/spending-hints.mjs";
import { defaultLedgerPath, DEFAULT_SPENDING_LEDGER_PATH } from "../src/llm/spending-guard.mjs";
import { ProviderRouter } from "../src/llm/provider-router.mjs";

test("Arena key alone configures the harness with arena-auto first", () => {
  const p = configuredProviders({ ARENA_API_KEY: "k" });
  assert.equal(p.length, 1);
  assert.equal(p[0].name, "arena");
  assert.equal(p[0].model, "arena-auto");
  assert.equal(p[0].baseUrl, "https://api.arena.ai/v1");
});

test("Arena goes first and other providers stay as fallback", () => {
  const p = configuredProviders({ ARENA_API_KEY: "k", ARENA_MODEL: "claude-x", ANTHROPIC_API_KEY: "a", ANTHROPIC_MODEL: "m" });
  assert.deepEqual(p.map((x) => x.name), ["arena", "anthropic"]);
  assert.equal(p[0].model, "claude-x");
  const explicit = configuredProviders({ ARENA_API_KEY: "k", ANTHROPIC_API_KEY: "a", ANTHROPIC_MODEL: "m", JARVIS_AGENT_PROVIDERS: "anthropic,arena" });
  assert.deepEqual(explicit.map((x) => x.name), ["anthropic", "arena"]);
});

test("classic chat router defaults to Arena when its key is set", () => {
  const r = ProviderRouter.fromEnv({ ARENA_API_KEY: "k" });
  const sel = r.selectProvider("general");
  assert.equal(sel.name, "arena");
  assert.equal(sel.provider.baseUrl, "https://api.arena.ai/v1/chat/completions");
});

test("readiness lists the missing switches by name only", () => {
  const r = harnessReadiness({ ARENA_API_KEY: "secret-value" });
  assert.equal(r.ready, false);
  assert.ok(r.problems.join(" ").includes("JARVIS_REMOTE_LLM_ENABLED"));
  assert.ok(!JSON.stringify(r).includes("secret-value"));
  const ok = harnessReadiness({ ARENA_API_KEY: "k", JARVIS_REMOTE_LLM_ENABLED: "true", JARVIS_REMOTE_HARD_CAPS: "false", JARVIS_REMOTE_USD_LIMIT_REQUEST: "1" });
  assert.equal(ok.ready, true);
});

test("serverless hosts keep the ledger in a writable temp dir", () => {
  assert.equal(defaultLedgerPath({}), DEFAULT_SPENDING_LEDGER_PATH);
  assert.equal(defaultLedgerPath({ VERCEL: "1" }), path.join(os.tmpdir(), "marcus-spending-ledger.json"));
  assert.equal(defaultLedgerPath({ VERCEL: "1", JARVIS_SPENDING_LEDGER_PATH: "/x/l.json" }), "/x/l.json");
});

test("spending refusals become actionable Hinglish hints", () => {
  assert.match(spendingHint({ code: "REMOTE_LLM_DISABLED" }).message, /JARVIS_REMOTE_LLM_ENABLED=true/);
  assert.match(spendingHint({ code: "USD_DAY_LIMIT" }).message, /JARVIS_REMOTE_USD_LIMIT_DAY/);
  assert.match(spendingHint({ provider: "arena", status: 401 }).message, /ARENA_API_KEY/);
  assert.equal(spendingHint({ code: "SOMETHING_ELSE" }), null);
});
