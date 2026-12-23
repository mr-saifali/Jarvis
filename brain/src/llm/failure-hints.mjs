/**
 * Honest, secret-free explanations for blocked/failed model work.
 * These travel with API errors and chat replies so the phone can show the real
 * reason and the exact one-line fix instead of a generic "could not confirm".
 */

const HINTS = {
  FRONTIER_DISABLED: [
    "Complex model route is switched off",
    "Set JARVIS_REMOTE_FRONTIER_ENABLED=true on the Brain and redeploy, or use a shorter request."
  ],
  REMOTE_LLM_DISABLED: [
    "Remote model requests are switched off",
    "Set JARVIS_REMOTE_LLM_ENABLED=true with positive budgets on the Brain and redeploy."
  ],
  REMOTE_BUDGET_NOT_CONFIGURED: [
    "Model budgets are not fully configured",
    "Set JARVIS_REMOTE_USD_LIMIT_REQUEST and the day/month request, token and USD caps, then redeploy."
  ],
  VISION_DISABLED: [
    "Vision model route is switched off",
    "Set JARVIS_REMOTE_VISION_ENABLED=true and an explicit JARVIS_LLM_VISION_MODEL, then redeploy."
  ],
  SPENDING_EMERGENCY_STOP: [
    "Model emergency stop is active",
    "Set JARVIS_SPENDING_EMERGENCY_STOP=false on the Brain and redeploy."
  ],
  PROVIDER_TIMEOUT: [
    "The model did not answer in time",
    "Retry in a moment; built-in commands still work without the model."
  ],
  PROVIDER_UNAVAILABLE: [
    "The model provider is overloaded",
    "Retry in a moment; built-in commands still work without the model."
  ],
  QUOTA_EXCEEDED: [
    "The model provider quota is exhausted",
    "Wait for the provider quota to reset; built-in commands still work."
  ],
  PLANNER_UNAVAILABLE: [
    "The action planner could not produce a validated plan",
    "Retry, or use a built-in phrase such as 'torch on karo' or 'Spotify kholo'."
  ]
};

/** @returns {{code:string, reason:string, fix:string}|null} */
export function failureHint(error) {
  if (!error) return null;
  const code = String(error.code || "");
  const message = String(error.message || "");
  if (HINTS[code]) {
    const [reason, fix] = HINTS[code];
    return { code, reason, fix };
  }
  if (/^(?:REQUEST|TOKEN|USD)_(?:DAY|MONTH)_LIMIT$/.test(code)) {
    return {
      code,
      reason: "The Brain's model limit for this window is full",
      fix: error.resetAt
        ? `Retry after ${new Date(error.resetAt).toISOString()}; built-in commands still work.`
        : "Retry later; built-in commands still work."
    };
  }
  if (/Gemini planner unavailable|Action planner unavailable/i.test(message)) {
    return {
      code: code || "PLANNER_UNAVAILABLE",
      reason: HINTS.PLANNER_UNAVAILABLE[0],
      fix: HINTS.PLANNER_UNAVAILABLE[1]
    };
  }
  if (/Nothing was queued|quota or rate limit|Set GEMINI_FLASH_MODEL/i.test(message)) {
    return {
      code: code || "PLANNER_UNAVAILABLE",
      reason: "The action planner rejected or could not reach the model",
      fix: "Retry, or use a built-in phrase such as 'torch on karo' or 'Spotify kholo'."
    };
  }
  return null;
}

/** Attach safe, user-visible reason/fix to an error without changing its class. */
export function explainFailure(error) {
  const hint = failureHint(error);
  if (hint) Object.assign(error, hint);
  return error;
}
