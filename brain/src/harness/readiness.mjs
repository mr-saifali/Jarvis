/**
 * One-glance check of everything the agent loop needs before a paid call:
 * a configured model, remote calls switched on and every hard budget set.
 * Lists Vercel variable names only, never values.
 */
import { spendingPolicy } from "../llm/spending-guard.mjs";
import { configuredProviders } from "./providers.mjs";

const BUDGET_VARS = {
  requestsPerDay: "JARVIS_REMOTE_REQUEST_LIMIT_DAY",
  requestsPerMonth: "JARVIS_REMOTE_REQUEST_LIMIT_MONTH",
  tokensPerDay: "JARVIS_REMOTE_TOKEN_LIMIT_DAY",
  tokensPerMonth: "JARVIS_REMOTE_TOKEN_LIMIT_MONTH",
  usdPerRequest: "JARVIS_REMOTE_USD_LIMIT_REQUEST",
  usdPerDay: "JARVIS_REMOTE_USD_LIMIT_DAY",
  usdPerMonth: "JARVIS_REMOTE_USD_LIMIT_MONTH"
};

export function harnessReadiness(env = process.env) {
  const problems = [];
  const providers = configuredProviders(env);
  if (!providers.length) problems.push("No model: set ARENA_API_KEY (or another provider key + model).");
  let policy = null;
  try { policy = spendingPolicy(env); } catch (e) { problems.push(String(e.message || e)); }
  if (policy) {
    if (policy.emergencyStop) problems.push("JARVIS_SPENDING_EMERGENCY_STOP is on.");
    if (!policy.remoteEnabled) problems.push("Set JARVIS_REMOTE_LLM_ENABLED=true.");
    const missing = Object.entries(BUDGET_VARS).filter(([k]) => !(policy[k] > 0)).map(([, v]) => v);
    if (missing.length) problems.push(`Set ${missing.join(", ")}.`);
  }
  return {
    ready: problems.length === 0,
    primary: providers[0] ? `${providers[0].name}/${providers[0].model}` : null,
    hardCaps: policy ? policy.capsEnabled : null,
    problems
  };
}
