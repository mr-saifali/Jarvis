import { TerminalError } from "./contracts.mjs";

export const SUPPORTED_TERMINAL_PROVIDERS = Object.freeze(["docker", "daytona"]);

function clean(value) {
  return String(value || "").trim().toLowerCase();
}

/**
 * Resolve the single provider shared by one-shot and persistent execution.
 * Conflicting explicit settings are an error, never a silent fallback.
 */
export function providerSelection(env = process.env) {
  const terminal = clean(env.JARVIS_TERMINAL_PROVIDER);
  const sandbox = clean(env.JARVIS_SANDBOX_PROVIDER);
  if (terminal && sandbox && terminal !== sandbox) {
    return {
      provider: null,
      error: new TerminalError(
        "PROVIDER_CONFIG_CONFLICT",
        "JARVIS_TERMINAL_PROVIDER and JARVIS_SANDBOX_PROVIDER must name the same provider.",
        500
      )
    };
  }
  const provider = terminal || sandbox || "docker";
  if (!SUPPORTED_TERMINAL_PROVIDERS.includes(provider)) {
    return {
      provider,
      error: new TerminalError(
        "UNSUPPORTED_SANDBOX_PROVIDER",
        "Supported sandbox providers are docker and daytona; no fallback provider is selected.",
        500
      )
    };
  }
  return { provider, error: null };
}

export function terminalProvider(env = process.env) {
  const selection = providerSelection(env);
  if (selection.error) throw selection.error;
  return selection.provider;
}
