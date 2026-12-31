import test from "node:test";
import assert from "node:assert/strict";
import { llmConfig, resolveModel, PRICES, priceFor } from "../src/llm/models.mjs";
import { ProviderRouter } from "../src/llm/provider-router.mjs";
import { estimatedCostUsd, spendingPolicy } from "../src/llm/spending-guard.mjs";
import { configuredProviders } from "../src/harness/providers.mjs";
import { harnessReadiness } from "../src/harness/readiness.mjs";

test("Arena key alone makes arena-auto the default for normal chat routes", () => {
  const cfg = llmConfig({ ARENA_API_KEY: "arena-test-key" });
  assert.equal(cfg.enabled, true);
  assert.equal(cfg.providers.arena.apiKey, "arena-test-key");
  assert.equal(cfg.providers.arena.baseUrl, "https://api.arena.ai/v1");
  for (const tier of ["fast", "smart", "frontier", "vision"]) {
    const m = resolveModel(tier, cfg);
    assert.equal(m.provider, "arena");
    assert.equal(m.model, "arena-auto");
    assert.equal(m.baseUrl, "https://api.arena.ai/v1");
  }
});

test("bare arena-auto and arena:arena-auto both select the Arena provider", () => {
  const env = { ARENA_API_KEY: "arena-test-key", JARVIS_LLM_MODEL: "arena-auto" };
  const cfg = llmConfig(env);
  assert.equal(resolveModel("chat", cfg).provider, "arena");
  assert.equal(resolveModel("chat", cfg).model, "arena-auto");
  const prefixed = llmConfig({ ...env, JARVIS_LLM_MODEL: "arena:arena-auto" });
  assert.equal(resolveModel("chat", prefixed).provider, "arena");
});

test("ARENA_MODEL alone switches normal chat, Harness and router together", () => {
  const env = { ARENA_API_KEY: "arena-test-key", ARENA_MODEL: "cheap-direct-model" };
  assert.equal(resolveModel("chat", llmConfig(env)).model, "cheap-direct-model");
  assert.equal(configuredProviders(env)[0].model, "cheap-direct-model");
  assert.equal(ProviderRouter.fromEnv(env).config.arena.model, "cheap-direct-model");
});

test("ARENA_MODEL=gpt-6-luna routes directly to Arena with real Luna pricing", () => {
  const env = { ARENA_API_KEY: "arena-test-key", ARENA_MODEL: "gpt-6-luna" };
  assert.equal(resolveModel("chat", llmConfig(env)).provider, "arena");
  assert.equal(resolveModel("chat", llmConfig(env)).model, "gpt-6-luna");
  assert.equal(configuredProviders(env)[0].model, "gpt-6-luna");
  assert.equal(ProviderRouter.fromEnv(env).config.arena.model, "gpt-6-luna");
  // Without a price entry, the spending guard would estimate $20/$80 per M
  // and block normal requests under the $0.50/day phone cap.
  assert.equal(priceFor("gpt-6-luna").input, 0.1);
  assert.equal(priceFor("gpt-6-luna").output, 0.5);
  assert.equal(priceFor("gpt-6-luna").cacheRead, 0.01);
  const typical = estimatedCostUsd("gpt-6-luna", { input: 3000, output: 1024 });
  assert.ok(typical < 0.01, `typical Luna call should be under a cent, got $${typical}`);
});

test("Gemini stays opt-in and never becomes the default when Arena key is set", () => {
  const cfg = llmConfig({ ARENA_API_KEY: "arena-test-key", GEMINI_API_KEY: "gemini-test-key" });
  assert.equal(resolveModel("chat", cfg).provider, "arena");
  const explicit = llmConfig({
    ARENA_API_KEY: "arena-test-key",
    GEMINI_API_KEY: "gemini-test-key",
    JARVIS_LLM_MODEL: "google:gemini-3.5-flash-lite"
  });
  assert.equal(resolveModel("chat", explicit).provider, "google");
});

test("cheap arena-auto estimate fits a $2/month phone-agent budget", () => {
  assert.ok(PRICES["arena-auto"]);
  assert.equal(priceFor("arena-auto").output, 2.5);
  const typical = estimatedCostUsd("arena-auto", { input: 3000, output: 1024 });
  assert.ok(typical < 0.01, `typical call should be under a cent, got $${typical}`);
  const env = {
    ARENA_API_KEY: "arena-test-key",
    JARVIS_REMOTE_LLM_ENABLED: "true",
    JARVIS_REMOTE_HARD_CAPS: "true",
    JARVIS_REMOTE_USD_LIMIT_REQUEST: "0.10",
    JARVIS_REMOTE_USD_LIMIT_DAY: "0.15",
    JARVIS_REMOTE_USD_LIMIT_MONTH: "2",
    JARVIS_REMOTE_REQUEST_LIMIT_DAY: "100",
    JARVIS_REMOTE_REQUEST_LIMIT_MONTH: "1000",
    JARVIS_REMOTE_TOKEN_LIMIT_DAY: "250000",
    JARVIS_REMOTE_TOKEN_LIMIT_MONTH: "2000000"
  };
  const policy = spendingPolicy(env);
  assert.equal(policy.usdPerMonth, 2);
  assert.ok(typical <= policy.usdPerRequest);
  assert.ok(ProviderRouter.fromEnv(env).config.defaultProvider === "arena");
  assert.equal(configuredProviders(env)[0].model, "arena-auto");
  assert.equal(harnessReadiness(env).ready, true);
});
