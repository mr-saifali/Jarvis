// Explicit test-only opt-in. Production defaults remain remote-deny.
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { clearSpendingGuardCacheForTests } from "../src/llm/spending-guard.mjs";

const KEYS = [
  "JARVIS_REMOTE_LLM_ENABLED",
  "JARVIS_REMOTE_REQUEST_LIMIT_DAY",
  "JARVIS_REMOTE_REQUEST_LIMIT_MONTH",
  "JARVIS_REMOTE_TOKEN_LIMIT_DAY",
  "JARVIS_REMOTE_TOKEN_LIMIT_MONTH",
  "JARVIS_REMOTE_USD_LIMIT_REQUEST",
  "JARVIS_REMOTE_USD_LIMIT_DAY",
  "JARVIS_REMOTE_USD_LIMIT_MONTH",
  "JARVIS_REMOTE_MAX_INPUT_TOKENS",
  "JARVIS_REMOTE_MAX_OUTPUT_TOKENS",
  "JARVIS_REMOTE_VISION_ENABLED",
  "JARVIS_REMOTE_FRONTIER_ENABLED",
  "JARVIS_SPENDING_EMERGENCY_STOP",
  "JARVIS_SPENDING_LEDGER_PATH",
  "JARVIS_BUDGET_DAILY_USD",
  "JARVIS_BUDGET_MONTHLY_USD",
  "JARVIS_BUDGET_HARD_STOP"
];

export function enableRemoteRequestsForTests(overrides = {}) {
  const original = new Map(KEYS.map((key) => [key, process.env[key]]));
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), "jarvis-remote-test-"));
  const values = {
    JARVIS_REMOTE_LLM_ENABLED: "true",
    JARVIS_REMOTE_REQUEST_LIMIT_DAY: "100",
    JARVIS_REMOTE_REQUEST_LIMIT_MONTH: "1000",
    JARVIS_REMOTE_TOKEN_LIMIT_DAY: "250000",
    JARVIS_REMOTE_TOKEN_LIMIT_MONTH: "2000000",
    JARVIS_REMOTE_USD_LIMIT_REQUEST: "5",
    JARVIS_REMOTE_USD_LIMIT_DAY: "25",
    JARVIS_REMOTE_USD_LIMIT_MONTH: "100",
    JARVIS_REMOTE_MAX_INPUT_TOKENS: "32768",
    JARVIS_REMOTE_MAX_OUTPUT_TOKENS: "4096",
    JARVIS_REMOTE_VISION_ENABLED: "true",
    JARVIS_REMOTE_FRONTIER_ENABLED: "true",
    JARVIS_SPENDING_EMERGENCY_STOP: "false",
    JARVIS_SPENDING_LEDGER_PATH: path.join(directory, "spending.json"),
    JARVIS_BUDGET_DAILY_USD: "25",
    JARVIS_BUDGET_MONTHLY_USD: "100",
    JARVIS_BUDGET_HARD_STOP: "true",
    ...overrides
  };
  for (const [key, value] of Object.entries(values)) {
    if (value === undefined) delete process.env[key];
    else process.env[key] = String(value);
  }
  clearSpendingGuardCacheForTests();
  let restored = false;
  return () => {
    if (restored) return;
    restored = true;
    for (const [key, value] of original) {
      if (value === undefined) delete process.env[key];
      else process.env[key] = value;
    }
    clearSpendingGuardCacheForTests();
    fs.rmSync(directory, { recursive: true, force: true });
  };
}
